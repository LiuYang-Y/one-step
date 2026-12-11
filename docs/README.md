# ONE STEP / ENGINEERING NOTES

**从工作区交互，到 Android 显示与输入系统**

这里集中说明 One Step 的模块边界、显示承载、输入事件和跨窗口内容传递。

1. [总体架构](ARCHITECTURE.md) — 理解 `:app` 与 `:hosting` 的职责。
2. [Virtual Display](VIRTUAL_DISPLAY.md) — 理解 Slot 如何获得、更新和释放显示资源。
3. [输入管线](INPUT_PIPELINE.md) — 理解触控事件如何经过校验并被转发。
4. [多任务与内容传递](MULTITASKING.md) — 理解工作区状态、拖放目标与分享流程。
5. [ADB / Shizuku](ADB_SETUP.md) — 理解系统能力的授权与连接入口。

> 文档基于源码静态阅读整理。未执行的构建、测试或设备验证不会被表述为已验证事实。
