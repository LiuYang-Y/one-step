<div align="center">

# ONE STEP / ENGINEERING NOTES

**从工作区交互，到 Android 显示与输入系统**

[← 返回项目首页](../README.md) · [English README](../README.en.md)

</div>

---

这里集中说明 One Step 的模块边界、显示承载、输入事件和跨窗口内容传递。建议按下面的顺序阅读。

| # | 文档 | 你会了解到 |
| :-: | --- | --- |
| 01 | [总体架构](ARCHITECTURE.md) | `:app` 与 `:hosting` 的职责与调用边界 |
| 02 | [Virtual Display](VIRTUAL_DISPLAY.md) | Slot 如何获得、更新和释放显示资源 |
| 03 | [输入管线](INPUT_PIPELINE.md) | 触控事件如何经过校验并被转发 |
| 04 | [多任务与内容传递](MULTITASKING.md) | 工作区状态、拖放目标与分享流程 |
| 05 | [ADB / Shizuku](ADB_SETUP.md) | 系统能力的授权与连接入口 |
| 06 | [项目开发与优化进度](PROJECT_PROGRESS.md) | 已落地的架构加固、流畅度优化、真机兼容修复与测试基线归档 |

> 文档基于源码静态阅读整理。未执行的构建、测试或设备验证不会被表述为已验证事实。
>
> The technical notes are currently written in Chinese.
