# VisionPulse AI 1.1.0

VisionPulse 在使用者同意螢幕分享後，擷取畫面、比對變化，並將符合差分閾值的 JPEG 傳給所選模型。懸浮視窗顯示模型回覆。最低支援 Android 10。

## 設定模型

- **Gemini** 使用 Google 的原生 generateContent API。輸入 Gemini API Key，再選擇或輸入支援圖片的模型 ID。
- **OpenAI 相容 API** 使用 Chat Completions 格式。輸入 HTTPS Base URL、該服務的 API Key 和支援圖片輸入的模型 ID。OpenAI 的預設網址為 `https://api.openai.com/v1`。地址也可以包含完整的 `/chat/completions` 路徑。
- 點選「儲存設定」。兩種 API 格式分別保留金鑰與模型設定。升級時會沿用 1.0.0 已儲存的 Gemini 設定。
- 點選「啟動畫面監控」，依畫面提示授予懸浮窗與螢幕分享權限。如果開啟系統設定授予懸浮窗權限，返回後再點一次「啟動畫面監控」。可從主畫面或通知停止監控。

## 修正內容

1. 建立虛擬顯示器前先註冊 MediaProjection.Callback。系統停止分享時會結束監控，並釋放虛擬顯示器與擷取用的 ImageReader。
2. 保護讀取畫面和關閉 ImageReader 的操作，並在監控工作取消時回收點陣圖。
3. 新增可自訂的模型 ID、OpenAI 相容端點、圖片請求與回覆解析，以及對應的本機測試。

## 建置與測試

使用 JDK 17 和 Android SDK 35。在 Windows 執行下列命令。

```powershell
.\gradlew.bat :app:testDebugUnitTest :app:assembleDebug
```

輸出檔位於 `app/build/outputs/apk/debug/app-debug.apk`。Android Studio 也可直接開啟此專案。自行重新建置時，簽章取決於當地的 Android 偵錯金鑰。
