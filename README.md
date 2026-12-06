# 富士快看 FujiViewer

用 Type-C 線把手機接上富士相機（X-T50 等），直接瀏覽記憶卡裡的照片、下載或刪除。

## 功能
- 縮圖牆：一行 **2 / 3 / 4 張** 切換（右上角 2·3·4 按鈕，會記住設定），依拍攝日期分組
- 點一下 → 全螢幕看大圖：左右滑換張、雙指縮放、雙擊放大、點一下隱藏工具列
- 大圖頁可 **下載** 或 **刪除** 單張
- 縮圖牆 **長按** 或按「多選」圖示進入多選：可逐張勾選、「選取這天」、全選，再一次下載或刪除
- 支援 JPG、HEIF、RAF（RAW 會顯示檔案內嵌的全尺寸 JPEG 預覽）、MOV/MP4（只顯示縮圖）
- 下載位置：照片 → `Pictures/FujiViewer`，影片 → `Movies/FujiViewer`（相簿 App 會直接看到）

## 相機設定（X-T50）
選單：**設定 ▸ 連接設定 ▸ 連接模式 ▸ USB讀卡器**
接上 Type-C、開機，手機會跳出「要用富士快看開啟嗎？」→ 選它並勾「預設」，之後插上就自動開啟。

## 編譯成 APK

### 方法 A：GitHub 自動編譯（不用裝任何東西）
1. 在 GitHub 建立新的 repository，把這個資料夾全部上傳（含 `.github` 隱藏資料夾）
2. 到 repository 的 **Actions** 分頁，等「Build APK」跑完（約 5 分鐘）
3. 點進該次執行，最下方 **Artifacts** 下載 `FujiViewer-apk`，解壓縮得到 `app-release.apk`
4. 傳到手機安裝（需允許「安裝未知來源應用程式」）

### 方法 B：Android Studio
1. 用 Android Studio 開啟此資料夾，等 Gradle 同步完成
2. 選單 **Build ▸ Build App Bundle(s) / APK(s) ▸ Build APK(s)**
3. 或手機開 USB 偵錯後直接按 ▶ 安裝

需求：Android 10 以上、手機支援 USB OTG（近年手機幾乎都支援）。

## 注意
- 縮圖是相機提供的小縮圖（約 160×120），一行 2 張時會稍微模糊，點開就是高畫質。
- 刪除走的是 PTP 標準指令；如果相機拒絕（例如照片有設定保護），App 會顯示失敗數量。
- 相機連著時，其他 App（如 Google 相簿的匯入）若先搶到 USB，請關掉後再按「連接相機」。

## 程式結構
```
app/src/main/java/com/fujiviewer/app/
├── MainActivity.kt        USB 插拔 / 權限廣播
├── PhotoViewModel.kt      狀態、選取、批次下載刪除
├── CameraRepository.kt    MTP/PTP 通訊、縮圖、RAF 預覽解析、存入相簿
└── ui/
    ├── AppRoot.kt         連線畫面、對話框
    ├── GridScreen.kt      縮圖牆（2/3/4 欄、多選）
    └── ViewerScreen.kt    全螢幕檢視（滑動、縮放）
```
