package com.liteweb3.browser

import android.annotation.SuppressLint
import android.content.Intent
import android.graphics.Bitmap
import android.net.Uri
import android.os.Bundle
import android.provider.OpenableColumns
import android.util.Log
import android.view.LayoutInflater
import android.view.View
import android.view.inputmethod.EditorInfo
import android.view.inputmethod.InputMethodManager
import android.widget.ImageButton
import android.widget.ImageView
import android.widget.LinearLayout
import android.widget.PopupMenu
import android.widget.TextView
import android.widget.Toast
import androidx.activity.OnBackPressedCallback
import androidx.activity.result.contract.ActivityResultContracts
import androidx.appcompat.app.AlertDialog
import androidx.appcompat.app.AppCompatActivity
import androidx.core.view.WindowCompat
import androidx.core.view.WindowInsetsCompat
import androidx.core.view.WindowInsetsControllerCompat
import androidx.core.view.isVisible
import com.google.android.material.bottomsheet.BottomSheetDialog
import com.google.android.material.button.MaterialButton
import com.google.android.material.dialog.MaterialAlertDialogBuilder
import com.google.android.material.switchmaterial.SwitchMaterial
import com.google.android.material.textfield.TextInputEditText
import com.liteweb3.browser.databinding.ActivityMainBinding
import org.mozilla.geckoview.GeckoResult
import org.mozilla.geckoview.GeckoRuntime
import org.mozilla.geckoview.GeckoSession
import org.mozilla.geckoview.GeckoSessionSettings
import org.mozilla.geckoview.GeckoView
import org.mozilla.geckoview.StorageController
import org.mozilla.geckoview.WebExtension
import org.mozilla.geckoview.WebExtensionController
import java.io.File
import java.io.FileOutputStream
import java.net.URLEncoder
import java.util.concurrent.atomic.AtomicLong

class MainActivity : AppCompatActivity() {

    private lateinit var binding: ActivityMainBinding
    private lateinit var runtime: GeckoRuntime

    private val tabs = mutableListOf<BrowserTab>()
    private val tabIdCounter = AtomicLong(1L)
    private var activeTabIndex = -1

    private val installedExtensions = linkedMapOf<String, WebExtension>()
    private val extensionActions = mutableMapOf<String, WebExtension.Action>()
    private val extensionIcons = mutableMapOf<String, Bitmap?>()
    private val extensionMetadata = mutableMapOf<String, ExtensionMetadata>()

    private var activePopupDialog: AlertDialog? = null
    private var isManualFullscreen = false
    private var isWebFullscreen = false

    private fun isActivityUsable(): Boolean = !isFinishing && !isDestroyed

    private fun runOnUiThreadIfUsable(
        action: () -> Unit,
        onUnavailable: () -> Unit = {}
    ) {
        runOnUiThread {
            if (isActivityUsable()) action() else onUnavailable()
        }
    }

    private data class ExtensionMetadata(
        val name: String,
        val version: String,
        val enabled: Boolean
    )

    private val xpiPickerLauncher = registerForActivityResult(
        ActivityResultContracts.OpenDocument()
    ) { uri: Uri? ->
        if (uri != null) {
            installExtensionFromLocalUri(uri)
        }
    }

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        binding = ActivityMainBinding.inflate(layoutInflater)
        setContentView(binding.root)

        runtime = LiteWeb3App.instance.geckoRuntime

        setupExtensionController()
        setupToolbar()
        setupBackNavigation()

        val initialUrl = handleIncomingIntent(intent) ?: HOME_URL
        createNewTab(initialUrl, switchTo = true)
    }

    override fun onNewIntent(intent: Intent) {
        super.onNewIntent(intent)
        val url = handleIncomingIntent(intent)
        if (url != null) {
            createNewTab(url, switchTo = true)
        }
    }

    private fun handleIncomingIntent(intent: Intent?): String? {
        if (intent?.action == Intent.ACTION_VIEW) {
            val data = intent.dataString
            if (!data.isNullOrBlank()) return data
        }
        return null
    }

    private fun setupToolbar() {
        binding.urlEditText.setOnEditorActionListener { view, actionId, _ ->
            if (actionId == EditorInfo.IME_ACTION_GO || actionId == EditorInfo.IME_ACTION_DONE) {
                val input = view.text?.toString()?.trim().orEmpty()
                if (input.isNotEmpty()) {
                    loadInputInActiveTab(input)
                    hideKeyboard(view)
                    view.clearFocus()
                }
                true
            } else {
                false
            }
        }

        binding.urlEditText.setOnFocusChangeListener { _, hasFocus ->
            if (hasFocus) {
                val current = currentTab()?.url.orEmpty()
                if (current == HOME_URL) {
                    binding.urlEditText.setText("")
                } else {
                    binding.urlEditText.setText(current)
                    binding.urlEditText.selectAll()
                }
            } else {
                updateAddressBar(currentTab()?.url.orEmpty())
            }
        }

        binding.btnRefresh.setOnClickListener {
            val tab = currentTab() ?: return@setOnClickListener
            if (tab.progress in 1..99) {
                tab.session.stop()
            } else {
                tab.session.reload()
            }
        }

        binding.btnBack.setOnClickListener {
            currentTab()?.session?.goBack()
        }

        binding.btnForward.setOnClickListener {
            currentTab()?.session?.goForward()
        }

        binding.btnHome.setOnClickListener {
            currentTab()?.let {
                it.url = HOME_URL
                it.session.loadUri(HOME_URL)
                updateAddressBar(HOME_URL)
            }
        }

        binding.btnExtensions.setOnClickListener {
            showExtensionsDialog()
        }

        binding.btnTabs.setOnClickListener {
            showTabsDialog()
        }

        binding.btnMenu.setOnClickListener { anchor ->
            showMainMenu(anchor)
        }

        binding.btnExitFullscreen.setOnClickListener {
            isManualFullscreen = false
            applyFullscreenUi(false)
        }

        updateThemeDependentUi()
    }

    private fun setupBackNavigation() {
        onBackPressedDispatcher.addCallback(this, object : OnBackPressedCallback(true) {
            override fun handleOnBackPressed() {
                if (isManualFullscreen || isWebFullscreen) {
                    if (isWebFullscreen) {
                        currentTab()?.session?.exitFullScreen()
                    }
                    isManualFullscreen = false
                    isWebFullscreen = false
                    applyFullscreenUi(false)
                    return
                }

                val tab = currentTab()
                if (tab != null && tab.canGoBack) {
                    tab.session.goBack()
                } else {
                    finish()
                }
            }
        })
    }

    private fun setupExtensionController() {
        val controller = try {
            runtime.webExtensionController
        } catch (e: RuntimeException) {
            Log.e(TAG, "Could not initialize the WebExtension controller", e)
            return
        }

        try {
            controller.promptDelegate = object : WebExtensionController.PromptDelegate {
                override fun onInstallPromptRequest(
                    extension: WebExtension,
                    permissions: Array<out String>,
                    origins: Array<out String>,
                    dataCollectionPermissions: Array<out String>
                ): GeckoResult<WebExtension.PermissionPromptResponse> {
                    val result = GeckoResult<WebExtension.PermissionPromptResponse>()
                    runOnUiThread {
                        if (!isActivityUsable()) {
                            result.complete(WebExtension.PermissionPromptResponse(false, false, false))
                            return@runOnUiThread
                        }
                        val name = getExtensionMetadata(extension).name
                        val permText = buildString {
                            append("Install \"$name\"?")
                            if (permissions.isNotEmpty()) {
                                append("\n\nPermissions:\n")
                                permissions.take(8).forEach { append("• ").append(it).append("\n") }
                                if (permissions.size > 8) append("• ...and ${permissions.size - 8} more")
                            }
                            if (origins.isNotEmpty()) {
                                append("\nSites access: ${origins.size} site pattern(s)")
                            }
                            if (dataCollectionPermissions.isNotEmpty()) {
                                append("\n\nData collection permissions requested (not granted):")
                                dataCollectionPermissions.take(8).forEach { append("\n• ").append(it) }
                                if (dataCollectionPermissions.size > 8) append("\n• ...and more")
                            }
                        }

                        try {
                            MaterialAlertDialogBuilder(this@MainActivity)
                                .setTitle("Add Extension")
                                .setMessage(permText)
                                .setCancelable(false)
                                .setPositiveButton("Allow") { _, _ ->
                                    result.complete(
                                        WebExtension.PermissionPromptResponse(
                                            isActivityUsable(),
                                            isActivityUsable(),
                                            false
                                        )
                                    )
                                }
                                .setNegativeButton("Cancel") { _, _ ->
                                    result.complete(
                                        WebExtension.PermissionPromptResponse(
                                            false,
                                            false,
                                            false
                                        )
                                    )
                                }
                                .show()
                        } catch (e: RuntimeException) {
                            Log.w(TAG, "Could not display the extension permission prompt", e)
                            result.complete(WebExtension.PermissionPromptResponse(false, false, false))
                        }
                    }
                    return result
                }
            }
        } catch (e: RuntimeException) {
            Log.w(TAG, "Could not configure the extension permission prompt", e)
        }

        try {
            controller.list().accept({ list ->
                runOnUiThreadIfUsable {
                    list.orEmpty().forEach(::registerExtension)
                }
            }, { error ->
                Log.w(TAG, "Could not load installed extensions", error)
            })
        } catch (e: RuntimeException) {
            Log.w(TAG, "Could not request the installed extensions list", e)
        }
    }

    private fun registerExtension(extension: WebExtension) {
        installedExtensions[extension.id] = extension
        extensionMetadata[extension.id] = readExtensionMetadata(extension)

        try {
            extension.metaData.icon?.getBitmap(32)?.accept({ bitmap ->
                if (bitmap != null) {
                    runOnUiThreadIfUsable { extensionIcons[extension.id] = bitmap }
                }
            }, { error ->
                Log.w(TAG, "Could not load the icon for ${extension.id}", error)
            })
        } catch (e: RuntimeException) {
            Log.w(TAG, "Could not request the icon for ${extension.id}", e)
        }

        try {
            extension.setActionDelegate(object : WebExtension.ActionDelegate {
                override fun onBrowserAction(
                    ext: WebExtension,
                    session: GeckoSession?,
                    action: WebExtension.Action
                ) {
                    runOnUiThreadIfUsable { extensionActions[ext.id] = action }
                    try {
                        action.icon?.getBitmap(32)?.accept({ bitmap ->
                            if (bitmap != null) {
                                runOnUiThreadIfUsable { extensionIcons[ext.id] = bitmap }
                            }
                        }, { error ->
                            Log.w(TAG, "Could not load the action icon for ${ext.id}", error)
                        })
                    } catch (e: RuntimeException) {
                        Log.w(TAG, "Could not request the action icon for ${ext.id}", e)
                    }
                }

                override fun onPageAction(
                    ext: WebExtension,
                    session: GeckoSession?,
                    action: WebExtension.Action
                ) {
                    runOnUiThreadIfUsable { extensionActions[ext.id] = action }
                }

                override fun onOpenPopup(
                    ext: WebExtension,
                    action: WebExtension.Action
                ): GeckoResult<GeckoSession> {
                    if (!isActivityUsable()) {
                        return GeckoResult.fromException(
                            IllegalStateException("Activity is no longer available")
                        )
                    }
                    runOnUiThreadIfUsable { extensionActions[ext.id] = action }
                    val popupSession = GeckoSession()
                    runOnUiThread {
                        if (!isActivityUsable()) {
                            popupSession.close()
                        } else {
                            showExtensionPopup(getExtensionMetadata(ext).name, popupSession)
                        }
                    }
                    return GeckoResult.fromValue(popupSession)
                }

                override fun onTogglePopup(
                    ext: WebExtension,
                    action: WebExtension.Action
                ): GeckoResult<GeckoSession>? {
                    if (!isActivityUsable()) return null
                    if (activePopupDialog?.isShowing == true) {
                        runOnUiThreadIfUsable {
                            activePopupDialog?.dismiss()
                            activePopupDialog = null
                        }
                        return null
                    }
                    return onOpenPopup(ext, action)
                }
            })
        } catch (e: RuntimeException) {
            Log.w(TAG, "Could not configure actions for ${extension.id}", e)
        }

        try {
            extension.setTabDelegate(object : WebExtension.TabDelegate {
                override fun onNewTab(
                    source: WebExtension,
                    details: WebExtension.CreateTabDetails
                ): GeckoResult<GeckoSession> {
                    if (!isActivityUsable()) {
                        return GeckoResult.fromException(
                            IllegalStateException("Activity is no longer available")
                        )
                    }
                    val targetUrl = details.url ?: HOME_URL
                    val makeActive = details.active != false
                    val newTab = createNewTab(targetUrl, switchTo = makeActive, loadImmediately = false)
                    return GeckoResult.fromValue(newTab.session)
                }
            })
        } catch (e: RuntimeException) {
            Log.w(TAG, "Could not configure tab creation for ${extension.id}", e)
        }
    }

    @SuppressLint("InflateParams")
    private fun showExtensionPopup(title: String, popupSession: GeckoSession) {
        if (!isActivityUsable()) {
            popupSession.close()
            return
        }
        activePopupDialog?.dismiss()

        val view = LayoutInflater.from(this).inflate(R.layout.dialog_extension_popup, null)
        val popupTitle = view.findViewById<TextView>(R.id.popupTitle)
        val popupClose = view.findViewById<ImageButton>(R.id.popupClose)
        val popupGeckoView = view.findViewById<GeckoView>(R.id.popupGeckoView)

        popupTitle.text = title
        popupSession.open(runtime)
        popupGeckoView.setSession(popupSession)

        popupSession.navigationDelegate = object : GeckoSession.NavigationDelegate {
            override fun onNewSession(session: GeckoSession, uri: String): GeckoResult<GeckoSession> {
                if (!isActivityUsable()) {
                    return GeckoResult.fromException(
                        IllegalStateException("Activity is no longer available")
                    )
                }
                val result = GeckoResult<GeckoSession>()
                runOnUiThreadIfUsable(
                    action = {
                        val tab = createNewTab(uri, switchTo = true, loadImmediately = false)
                        activePopupDialog?.dismiss()
                        result.complete(tab.session)
                    },
                    onUnavailable = {
                        result.completeExceptionally(
                            IllegalStateException("Activity is no longer available")
                        )
                    }
                )
                return result
            }
        }

        val dialog = MaterialAlertDialogBuilder(this)
            .setView(view)
            .setOnDismissListener {
                popupGeckoView.releaseSession()
                popupSession.close()
                activePopupDialog = null
            }
            .create()

        popupClose.setOnClickListener {
            dialog.dismiss()
        }

        activePopupDialog = dialog
        dialog.show()
    }

    private fun createNewTab(
        url: String = HOME_URL,
        switchTo: Boolean = true,
        loadImmediately: Boolean = true
    ): BrowserTab {
        val settings = GeckoSessionSettings.Builder()
            .userAgentMode(GeckoSessionSettings.USER_AGENT_MODE_MOBILE)
            .suspendMediaWhenInactive(true)
            .build()

        val session = GeckoSession(settings)
        val tab = BrowserTab(
            id = tabIdCounter.getAndIncrement(),
            session = session,
            url = url,
            title = if (url == HOME_URL) "LiteWeb3" else url
        )

        attachSessionDelegates(tab)
        session.open(runtime)
        session.setActive(false)

        tabs.add(tab)
        if (switchTo || activeTabIndex == -1) {
            switchToTab(tabs.lastIndex)
        }
        updateTabCountBadge()

        if (loadImmediately && url.isNotBlank()) {
            session.loadUri(url)
        }

        return tab
    }

    private fun attachSessionDelegates(tab: BrowserTab) {
        val session = tab.session

        session.navigationDelegate = object : GeckoSession.NavigationDelegate {
            override fun onLocationChange(
                s: GeckoSession,
                url: String?,
                perms: MutableList<GeckoSession.PermissionDelegate.ContentPermission>,
                hasUserGesture: Boolean
            ) {
                tab.url = url ?: HOME_URL
                if (tab === currentTab()) {
                    runOnUiThread {
                        if (isActivityUsable() &&
                            tab === currentTab() && !binding.urlEditText.hasFocus()
                        ) {
                            updateAddressBar(tab.url)
                        }
                    }
                }
            }

            override fun onCanGoBack(s: GeckoSession, canGoBack: Boolean) {
                tab.canGoBack = canGoBack
                if (tab === currentTab()) {
                    runOnUiThread {
                        if (isActivityUsable() && tab === currentTab()) {
                            updateNavButtons(tab)
                        }
                    }
                }
            }

            override fun onCanGoForward(s: GeckoSession, canGoForward: Boolean) {
                tab.canGoForward = canGoForward
                if (tab === currentTab()) {
                    runOnUiThread {
                        if (isActivityUsable() && tab === currentTab()) {
                            updateNavButtons(tab)
                        }
                    }
                }
            }

            override fun onNewSession(s: GeckoSession, uri: String): GeckoResult<GeckoSession> {
                if (!isActivityUsable()) {
                    return GeckoResult.fromException(
                        IllegalStateException("Activity is no longer available")
                    )
                }
                val result = GeckoResult<GeckoSession>()
                runOnUiThreadIfUsable(
                    action = {
                        val newTab = createNewTab(uri, switchTo = true, loadImmediately = false)
                        result.complete(newTab.session)
                    },
                    onUnavailable = {
                        result.completeExceptionally(
                            IllegalStateException("Activity is no longer available")
                        )
                    }
                )
                return result
            }
        }

        session.progressDelegate = object : GeckoSession.ProgressDelegate {
            override fun onProgressChange(s: GeckoSession, progress: Int) {
                tab.progress = progress
                if (tab === currentTab()) {
                    runOnUiThread {
                        if (isFinishing || isDestroyed || tab !== currentTab()) {
                            return@runOnUiThread
                        }
                        binding.progressBar.isVisible = progress in 1..99
                        binding.progressBar.progress = progress
                        binding.btnRefresh.setImageResource(
                            if (progress in 1..99) R.drawable.ic_close else R.drawable.ic_refresh
                        )
                    }
                }
            }
        }

        session.contentDelegate = object : GeckoSession.ContentDelegate {
            override fun onTitleChange(s: GeckoSession, title: String?) {
                tab.title = if (!title.isNullOrBlank()) title else tab.url
            }

            override fun onFullScreen(s: GeckoSession, fullScreen: Boolean) {
                isWebFullscreen = fullScreen
                runOnUiThread {
                    if (isActivityUsable()) {
                        applyFullscreenUi(fullScreen || isManualFullscreen)
                    }
                }
            }

            override fun onCrash(s: GeckoSession) {
                Log.e(TAG, "Gecko content process crashed for tab ${tab.id} (${tab.url})")
            }

            override fun onKill(s: GeckoSession) {
                Log.e(TAG, "Gecko content process killed for tab ${tab.id} (${tab.url})")
            }
        }
    }

    private fun switchToTab(index: Int) {
        if (index !in tabs.indices) return

        val tab = tabs[index]
        activeTabIndex = index
        tabs.forEachIndexed { tabIndex, browserTab ->
            browserTab.session.setActive(tabIndex == index)
        }

        if (binding.geckoView.session !== tab.session) {
            binding.geckoView.setSession(tab.session)
        }
        updateAddressBar(tab.url)
        updateNavButtons(tab)
        binding.progressBar.isVisible = tab.progress in 1..99
        binding.progressBar.progress = tab.progress
        updateTabCountBadge()
    }

    private fun closeTab(index: Int) {
        if (index !in tabs.indices) return
        val removed = tabs.removeAt(index)
        removed.session.setActive(false)
        if (binding.geckoView.session === removed.session) {
            binding.geckoView.releaseSession()
        }
        removed.session.close()

        if (tabs.isEmpty()) {
            activeTabIndex = -1
            createNewTab(HOME_URL, switchTo = true)
            return
        }

        val nextIndex = index.coerceAtMost(tabs.lastIndex)
        activeTabIndex = -1
        switchToTab(nextIndex)
    }

    private fun currentTab(): BrowserTab? {
        return tabs.getOrNull(activeTabIndex)
    }

    private fun loadInputInActiveTab(rawInput: String) {
        val url = normalizeUrl(rawInput)
        currentTab()?.let {
            it.url = url
            it.session.loadUri(url)
            updateAddressBar(url)
        }
    }

    private fun normalizeUrl(input: String): String {
        val trimmed = input.trim()
        if (trimmed.startsWith("http://") ||
            trimmed.startsWith("https://") ||
            trimmed.startsWith("about:") ||
            trimmed.startsWith("resource://") ||
            trimmed.startsWith("file://")
        ) {
            return trimmed
        }
        val looksLikeDomain = !trimmed.contains(" ") && trimmed.contains(".")
        return if (looksLikeDomain) {
            "https://$trimmed"
        } else {
            val encoded = URLEncoder.encode(trimmed, "UTF-8")
            "https://duckduckgo.com/?q=$encoded"
        }
    }

    private fun updateAddressBar(url: String) {
        val display = if (url == HOME_URL || url == "about:blank") "" else url
        binding.urlEditText.setText(display)
    }

    private fun updateNavButtons(tab: BrowserTab) {
        binding.btnBack.isEnabled = tab.canGoBack
        binding.btnBack.alpha = if (tab.canGoBack) 1.0f else 0.35f

        binding.btnForward.isEnabled = tab.canGoForward
        binding.btnForward.alpha = if (tab.canGoForward) 1.0f else 0.35f
    }

    private fun updateTabCountBadge() {
        binding.tabCountText.text = tabs.size.toString()
    }

    private fun updateThemeDependentUi() {
        val isDark = LiteWeb3App.isDarkModeEnabled(this)
        @Suppress("DEPRECATION")
        window.statusBarColor = getColor(R.color.surface_bar)
        @Suppress("DEPRECATION")
        window.navigationBarColor = getColor(R.color.surface_bar)
        val controller = WindowCompat.getInsetsController(window, binding.root)
        controller.isAppearanceLightStatusBars = !isDark
        controller.isAppearanceLightNavigationBars = !isDark
    }

    private fun applyFullscreenUi(enabled: Boolean) {
        binding.topBar.isVisible = !enabled
        binding.bottomBar.isVisible = !enabled
        binding.btnExitFullscreen.isVisible = enabled && isManualFullscreen

        val controller = WindowCompat.getInsetsController(window, binding.root)
        if (enabled) {
            controller.systemBarsBehavior =
                WindowInsetsControllerCompat.BEHAVIOR_SHOW_TRANSIENT_BARS_BY_SWIPE
            controller.hide(WindowInsetsCompat.Type.systemBars())
        } else {
            controller.show(WindowInsetsCompat.Type.systemBars())
            updateThemeDependentUi()
        }
    }

    private fun showMainMenu(anchor: View) {
        if (!isActivityUsable()) return
        val tab = currentTab() ?: return
        val isDark = LiteWeb3App.isDarkModeEnabled(this)

        val popup = PopupMenu(this, anchor)
        popup.menu.add(0, 1, 0, "New Tab")
        popup.menu.add(0, 2, 1, if (tab.isDesktopMode) "Mobile Site" else "Desktop Site")
        popup.menu.add(0, 3, 2, if (isDark) "Switch to Day Mode" else "Switch to Dark Mode")
        popup.menu.add(0, 4, 3, "Fullscreen Game Mode")
        popup.menu.add(0, 5, 4, "Extensions Manager")
        popup.menu.add(0, 6, 5, "Share Page")
        popup.menu.add(0, 7, 6, "Clear Cache & Cookies")

        popup.setOnMenuItemClickListener { item ->
            when (item.itemId) {
                1 -> createNewTab(HOME_URL, switchTo = true)
                2 -> {
                    tab.isDesktopMode = !tab.isDesktopMode
                    tab.session.settings.userAgentMode = if (tab.isDesktopMode) {
                        GeckoSessionSettings.USER_AGENT_MODE_DESKTOP
                    } else {
                        GeckoSessionSettings.USER_AGENT_MODE_MOBILE
                    }
                    tab.session.reload()
                    toast(if (tab.isDesktopMode) "Desktop mode ON" else "Mobile mode ON")
                }
                3 -> LiteWeb3App.instance.applyColorScheme(!isDark)
                4 -> {
                    isManualFullscreen = true
                    applyFullscreenUi(true)
                    toast("Tap × button anytime to exit fullscreen")
                }
                5 -> showExtensionsDialog()
                6 -> {
                    val shareIntent = Intent(Intent.ACTION_SEND).apply {
                        type = "text/plain"
                        putExtra(Intent.EXTRA_TEXT, tab.url)
                    }
                    startActivity(Intent.createChooser(shareIntent, "Share URL"))
                }
                7 -> {
                    runtime.storageController.clearData(StorageController.ClearFlags.ALL)
                        .accept({
                            runOnUiThreadIfUsable { toast("Cache & cookies cleared") }
                        }, {
                            runOnUiThreadIfUsable { toast("Failed to clear data") }
                        })
                }
            }
            true
        }
        popup.show()
    }

    @SuppressLint("InflateParams")
    private fun showTabsDialog() {
        if (!isActivityUsable()) return
        val dialog = BottomSheetDialog(this)
        val view = LayoutInflater.from(this).inflate(R.layout.dialog_tabs, null)
        val container = view.findViewById<LinearLayout>(R.id.tabsContainer)
        val btnNewTab = view.findViewById<MaterialButton>(R.id.btnNewTabSheet)

        fun render() {
            container.removeAllViews()
            tabs.forEachIndexed { idx, tab ->
                val row = LayoutInflater.from(this).inflate(R.layout.item_tab, container, false)
                val titleView = row.findViewById<TextView>(R.id.tabTitle)
                val urlView = row.findViewById<TextView>(R.id.tabUrl)
                val closeBtn = row.findViewById<ImageButton>(R.id.btnCloseTab)

                titleView.text = tab.title
                urlView.text = if (tab.url == HOME_URL) "LiteWeb3 Home" else tab.url
                row.isSelected = idx == activeTabIndex
                row.alpha = if (idx == activeTabIndex) 1.0f else 0.78f

                row.setOnClickListener {
                    switchToTab(idx)
                    dialog.dismiss()
                }
                closeBtn.setOnClickListener {
                    closeTab(idx)
                    if (tabs.isEmpty()) dialog.dismiss() else render()
                }
                container.addView(row)
            }
        }

        btnNewTab.setOnClickListener {
            createNewTab(HOME_URL, switchTo = true)
            dialog.dismiss()
        }

        render()
        dialog.setContentView(view)
        dialog.show()
    }

    @SuppressLint("InflateParams")
    private fun showExtensionsDialog() {
        if (!isActivityUsable()) return
        val dialog = BottomSheetDialog(this)
        val view = LayoutInflater.from(this).inflate(R.layout.dialog_extensions, null)
        val listContainer = view.findViewById<LinearLayout>(R.id.extensionsListContainer)
        val emptyText = view.findViewById<TextView>(R.id.extensionsEmptyText)
        val urlInput = view.findViewById<TextInputEditText>(R.id.extUrlInput)
        val btnInstallUrl = view.findViewById<MaterialButton>(R.id.btnInstallUrl)
        val btnPickXpi = view.findViewById<MaterialButton>(R.id.btnPickXpi)
        val btnOpenStore = view.findViewById<MaterialButton>(R.id.btnOpenStore)
        val chipMetaMask = view.findViewById<MaterialButton>(R.id.chipMetaMask)
        val chipUblock = view.findViewById<MaterialButton>(R.id.chipUblock)

        fun renderExtensions() {
            listContainer.removeAllViews()
            emptyText.isVisible = installedExtensions.isEmpty()

            installedExtensions.values.forEach { ext ->
                val row = LayoutInflater.from(this).inflate(R.layout.item_extension, listContainer, false)
                val iconView = row.findViewById<ImageView>(R.id.extIcon)
                val nameView = row.findViewById<TextView>(R.id.extName)
                val verView = row.findViewById<TextView>(R.id.extVersion)
                val openBtn = row.findViewById<MaterialButton>(R.id.btnExtOpen)
                val toggleSwitch = row.findViewById<SwitchMaterial>(R.id.extEnableSwitch)
                val removeBtn = row.findViewById<ImageButton>(R.id.btnExtRemove)

                val metadata = getExtensionMetadata(ext)
                nameView.text = metadata.name
                verView.text = "v${metadata.version}"

                val cachedIcon = extensionIcons[ext.id]
                if (cachedIcon != null) {
                    iconView.setImageBitmap(cachedIcon)
                }

                val action = extensionActions[ext.id]
                openBtn.isEnabled = metadata.enabled && action != null
                openBtn.setOnClickListener {
                    val act = extensionActions[ext.id]
                    if (act != null) {
                        dialog.dismiss()
                        act.click()
                    } else {
                        toast("Open a website first to activate extension popup")
                    }
                }

                toggleSwitch.isChecked = metadata.enabled
                toggleSwitch.setOnCheckedChangeListener { _, checked ->
                    val controller = runtime.webExtensionController
                    val op = if (checked) {
                        controller.enable(ext, WebExtensionController.EnableSource.USER)
                    } else {
                        controller.disable(ext, WebExtensionController.EnableSource.USER)
                    }
                   op.accept({ updated ->
                       if (updated != null) {
                           runOnUiThreadIfUsable {
                               registerExtension(updated)
                               renderExtensions()
                           }
                       }
                   }, {
                       runOnUiThreadIfUsable { toast("Could not update extension state") }
                   })
                }

                removeBtn.setOnClickListener {
                    runtime.webExtensionController.uninstall(ext).accept({
                        runOnUiThreadIfUsable {
                            installedExtensions.remove(ext.id)
                            extensionActions.remove(ext.id)
                            extensionIcons.remove(ext.id)
                            extensionMetadata.remove(ext.id)
                            toast("Extension removed")
                            renderExtensions()
                        }
                    }, {
                        runOnUiThreadIfUsable { toast("Uninstall failed") }
                    })
                }

                listContainer.addView(row)
            }
        }

        // Refresh from GeckoView controller
        try {
            runtime.webExtensionController.list().accept({ list ->
                runOnUiThreadIfUsable {
                    installedExtensions.clear()
                    extensionMetadata.clear()
                    list.orEmpty().forEach { registerExtension(it) }
                    renderExtensions()
                }
            }, { error ->
                Log.w(TAG, "Could not refresh installed extensions", error)
                runOnUiThreadIfUsable { renderExtensions() }
            })
        } catch (e: RuntimeException) {
            Log.w(TAG, "Could not request the installed extensions list", e)
            renderExtensions()
        }

        btnInstallUrl.setOnClickListener {
            val rawUrl = urlInput.text?.toString()?.trim().orEmpty()
            if (rawUrl.isEmpty()) {
                toast("Paste a direct .xpi extension link")
                return@setOnClickListener
            }
            installExtensionFromUri(rawUrl) {
                renderExtensions()
                urlInput.setText("")
            }
        }

        btnPickXpi.setOnClickListener {
            dialog.dismiss()
            xpiPickerLauncher.launch(arrayOf("*/*"))
        }

        btnOpenStore.setOnClickListener {
            dialog.dismiss()
            createNewTab("https://addons.mozilla.org/en-US/android/extensions/", switchTo = true)
        }

        chipMetaMask.setOnClickListener {
            dialog.dismiss()
            createNewTab("https://addons.mozilla.org/en-US/firefox/addon/ether-metamask/", switchTo = true)
        }

        chipUblock.setOnClickListener {
            dialog.dismiss()
            createNewTab("https://addons.mozilla.org/en-US/firefox/addon/ublock-origin/", switchTo = true)
        }

        dialog.setContentView(view)
        dialog.show()
    }

    private fun installExtensionFromLocalUri(uri: Uri) {
        try {
            val fileName = queryDisplayName(uri) ?: "extension_${System.currentTimeMillis()}.xpi"
            val extDir = File(cacheDir, "xpi_imports").apply { mkdirs() }
            val outFile = File(extDir, fileName)

            contentResolver.openInputStream(uri)?.use { input ->
                FileOutputStream(outFile).use { output ->
                    input.copyTo(output)
                }
            } ?: run {
                toast("Unable to read selected file")
                return
            }

            installExtensionFromUri("file://${outFile.absolutePath}")
        } catch (e: Exception) {
            toast("Import failed: ${e.message}")
        }
    }

    private fun installExtensionFromUri(uri: String, onSuccess: (() -> Unit)? = null) {
        toast("Installing extension...")
        try {
            runtime.webExtensionController.install(uri).accept(
                { ext: WebExtension? ->
                    if (ext != null) {
                        runOnUiThreadIfUsable {
                            registerExtension(ext)
                            toast("Installed: ${getExtensionMetadata(ext).name}")
                            onSuccess?.invoke()
                        }
                    }
                },
                { err: Throwable? ->
                    runOnUiThreadIfUsable {
                        toast("Install failed: ${err?.message ?: "unknown error"}")
                    }
                }
            )
        } catch (e: RuntimeException) {
            Log.w(TAG, "Could not start extension installation", e)
            toast("Install failed: ${e.message ?: "unknown error"}")
        }
    }

    private fun getExtensionMetadata(extension: WebExtension): ExtensionMetadata =
        extensionMetadata[extension.id] ?: readExtensionMetadata(extension).also {
            extensionMetadata[extension.id] = it
        }

    private fun readExtensionMetadata(extension: WebExtension): ExtensionMetadata =
        try {
            val metadata = extension.metaData
            ExtensionMetadata(
                name = metadata.name ?: extension.id,
                version = metadata.version ?: "1.0",
                enabled = metadata.enabled
            )
        } catch (e: RuntimeException) {
            Log.w(TAG, "Could not read metadata for ${extension.id}", e)
            ExtensionMetadata(extension.id, "1.0", false)
        }

    private fun queryDisplayName(uri: Uri): String? {
        contentResolver.query(uri, null, null, null, null)?.use { cursor ->
            if (cursor.moveToFirst()) {
                val idx = cursor.getColumnIndex(OpenableColumns.DISPLAY_NAME)
                if (idx >= 0) return cursor.getString(idx)
            }
        }
        return null
    }

    private fun hideKeyboard(view: View) {
        val imm = getSystemService(INPUT_METHOD_SERVICE) as InputMethodManager
        imm.hideSoftInputFromWindow(view.windowToken, 0)
    }

    private fun toast(message: String) {
        Toast.makeText(this, message, Toast.LENGTH_SHORT).show()
    }

    override fun onDestroy() {
        activePopupDialog?.dismiss()
        binding.geckoView.releaseSession()
        tabs.forEach {
            it.session.close()
        }
        tabs.clear()
        super.onDestroy()
    }

    companion object {
        private const val TAG = "LiteWeb3"
        const val HOME_URL = "https://duckduckgo.com"
    }
}
