# 声幕 2 · EchoBar

Android 实时双语字幕、滚动弹幕和音视频文件翻译。可在 [Releases](https://github.com/cxu20416-ops/echo-bar/releases/latest) 下载签名 APK。

## 安装和使用

2.0.1 可直接覆盖安装 2.0.0。2.0 起使用独立包名 `com.echobar.app.stable` 和固定发布签名，可与 1.x 共存。旧版历史、设置和密钥不会自动迁移，请先在旧版导出需要的记录。

1. 选择麦克风或系统内录，允许录音和悬浮窗。内录需要 Android 10 以上，且播放应用必须允许捕获。系统语音引擎内录另需 Android 13 以上和兼容的语音服务。
2. 西班牙语可直接使用内置流式识别。对话选极速，视频选均衡，课程选精准。在「更多」中可设置术语、蓝牙输入偏好、原文样式和省电模式。蓝牙路由由系统决定。
3. 浮窗可暂停、继续、回看或切换弹幕。可在系统快捷设置中添加声幕磁贴。听译和文件处理请分开使用。
4. 「译文件」读取系统解码器支持的音视频。历史可按会话筛选，导出 TXT、Markdown、SRT 或 VTT。字幕时间按音频位置计算，实时听译从启动时计时。
5. 可收藏生词、使用系统朗读和间隔复习。AI 笔记和讲解需自行配置 Gemini。

## 数据流向与限制

- 内置 Vosk 仅在本机识别西语。Google 和 Bing 在线翻译接收识别文本，包括启用中的草稿。免费接口可能限流或失效，失败时会尝试切换。网络积压过多时实时模式可能跳段。
- 其他语言可用系统语音服务，收音、联网和自动切换语言取决于设备与服务支持。
- Gemini 按语音停顿分段请求，会发送音频和近期上下文。AI 学习功能会发送相关文本，可能产生费用。用量估算仅供参考。历史保存在应用本地，导出后请自行保管。

## 构建

使用 JDK 17、Android SDK 37.0、Python 3 和 Gradle 9.3.1。在根目录执行以下命令。

```sh
python3 prepare_model.py
gradle testDebugUnitTest lintDebug assembleDebug assembleRelease
```

构建前下载并校验 [Alpha Cephei 西语小模型 0.42](https://alphacephei.com/vosk/models)，原始压缩包不提交到 Git。随包提供 Apache 2.0 许可和来源说明。Debug 使用独立包名，Release 需自行签名。CI 只验证构建，不发布临时签名包。
