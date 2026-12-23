# LiteWeb3 — Lightweight Android Web3 & Extension Browser

**LiteWeb3** ek fast, lightweight Android browser hai jo **GeckoView (Firefox Engine)** par bana hai.

## Features
- **Real WebExtensions (`.xpi`) support:** Firefox Add-ons Store, direct `.xpi` URL, ya local `.xpi` file se extensions install karo (e.g., MetaMask, uBlock Origin, Dark Reader).
- **Extension Popup Support:** Puzzle icon se installed extensions open karo (Web3 wallet popup dialog included).
- **Web3 & Gaming Ready:** Hardware acceleration, WebGL / WebGL2, WebAssembly, Desktop Site toggle, aur Fullscreen Game Mode.
- **Dark Mode & Day (Light) Mode:** 3-dot menu se ek tap mein switch karo (home page bhi automatically match hota hai).
- **Multi-Tab Support:** Clean tab switcher + URL bar + back/forward/reload + clear cache/cookies.

---

## GitHub Cloud Build se APK Kaise Banayein (Bina Coding ke!)

1. **GitHub account banao** (agar nahi hai): https://github.com
2. **Naya Repository banao:**
   - Top right `+` → **New repository**
   - Naam do: `LiteWeb3`
   - Visibility: **Public** ya **Private** (dono mein free hai)
   - **Create repository** dabao
3. **Is folder ki saari files upload karo:**
   - **uploading an existing file** par click karo (ya Git / GitHub Desktop use karo).
   - **Important:** Hidden `.github/workflows/build-apk.yml` folder zaroor upload hona chahiye! (Browser upload mein agar `.github` folder na aaye, to GitHub par **Add file → Create new file** mein file ka naam `.github/workflows/build-apk.yml` likh kar uska content paste kar dena — sabse easy!)
4. **APK Build chalao:**
   - Upar **Actions** tab mein jao.
   - Left side mein **Build LiteWeb3 APK** select karo → **Run workflow** dabao (agar automatic start na hua ho).
   - 3–5 minute wait karo jab tak green tick (✅) na aa jaye.
5. **APK Download karke Phone mein Install karo:**
   - Green tick wale run par click karo.
   - Neeche **Artifacts** section mein **LiteWeb3-debug-apk** par click karke zip download karo.
   - Zip extract karke `app-debug.apk` phone mein install kar lo!
