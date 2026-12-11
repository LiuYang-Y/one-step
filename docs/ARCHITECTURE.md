# 01 / 总体架构

> **Architecture** · 模块职责、关键对象与调用边界

## 设计概览

`:app` 处理用户可见的工作区、Slot 状态和内容传递；`:hosting` 提供宿主服务，负责显示资源和输入注入相关工作。

```mermaid
flowchart TB
 subgraph APP[":app · Presentation & Coordination"]
  UI["Compose 工作区 UI"] --> SLOT["Slot 状态 / 转场"]
  UI --> TRANSFER["Transfer Shelf"]
  ACCESS["Shizuku / ADB 接入"] --> SLOT
 end
 subgraph HOST[":hosting · Display & Input"]
  CTRL["VdHostController / ShellPort"] --> SERVICE["HostShellService"]
  SERVICE --> VD["VdHostService"]
  SERVICE --> INPUT["TouchStreamSanitizer"]
  VD --> RESOURCE["Display / Surface 生命周期"]
 end
 SLOT --> CTRL
```

## 模块边界

| 模块 | 主要职责 |
|---|---|
| `:app` | Activity、Compose UI、工作区交互、状态与传递流程 |
| `:hosting` | Host 服务、Virtual Display、Surface、输入注入与清理 |

`:hosting` 通过 Gradle project dependency 被 `:app` 引用，是项目内部实现模块，不应误称为成熟通用 SDK。

## 关键组件

- `MainActivity`：应用入口、窗口配置及传递状态协调。
- `VdHostController` / `ShellPort`：应用侧与宿主能力之间的控制边界。
- `HostShellService`：输入注入入口与集中资源清理。
- `VdHostService`：维护 Slot 对应的显示承载状态。
- `TouchStreamSanitizer`：跟踪并清理触控事件流中的异常状态。
- `OneStepTransferShelf`：识别传递内容、解析拖放目标并构造目标显示命令。

## 生命周期与清理

`releaseAllResources()` 集中清理触控清理器、IME policy、音频捕获、已托管包状态、fallback poller、pending checks、Virtual Display 和 Surface。集中清理仍需通过反复启动/停止与异常退出测试验证。

## 设计边界

Android 版本和厂商 ROM 会影响显示、输入和后台服务行为。不能仅凭源码结构推断设备兼容率、帧率或内存占用。

[← 文档导航](README.md) · [下一篇：Virtual Display →](VIRTUAL_DISPLAY.md)
