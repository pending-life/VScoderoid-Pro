# GitHub Actions se APK banana aur download karna

## Upload / push command (Termux)
Project folder me:
```bash
cd ~/vsc-release/VScoderoid-beta-main || exit 1
git status --short
git add -A
git commit -m "Update VScoderoid SAF FSA workspace"
git push origin main
```
Agar `not a git repository` aaye, to yah folder Git clone nahi hai. ZIP ko GitHub repository me upload/replace karein ya pehle clone karein; `git init` karke existing remote history ke bina push na karein.

## GitHub se APK
1. GitHub repository → Actions → `build` workflow.
2. Run complete hone par green check dekhein.
3. Actions run → Artifacts → `VScoderoid-Pro-apk` download karein.
4. Release bhi banega: repository → Releases → sabse naya `v1.0.N` → `VScoderoid-Pro-v1.0.N.apk`.

Workflow me source gates SAF bridge, SAF/FSA mode references, sync throttle/conflict handler aur workspace switching ke symbols verify karte hain. APK build + signature verify fail hone par release publish nahi hoga.

## Important
- Existing `signing/beta.keystore` aur uska password preserve karein. Is key ko badalne se existing installed APK par update install nahi hoga.
- `VERSION_CODE` hamesha badhna chahiye.
- Yeh workflow build/signature/source-gate verify karta hai; Android phone par actual SAF provider sync aur folder-switch behaviour ka runtime test nahi kar sakta.
