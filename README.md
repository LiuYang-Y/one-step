<div align="center">

<img src="docs/images/one-step-banner.svg" width="100%" alt="One Step brand banner">

# One Step
### 把 Android 多任务操作，变成一个连续的工作空间。

**One Step** 是一个面向 Android 的多窗口工作区项目，围绕 Virtual Display、跨窗口触控与内容传递，探索在移动设备上组织多个应用的另一种方式。

`ANDROID` · `KOTLIN` · `JETPACK COMPOSE` · `VIRTUAL DISPLAY`

[核心能力](#核心能力) · [系统架构](#系统架构) · [项目结构](#项目结构) · [技术文档](docs/README.md)

![Platform](https://img.shields.io/badge/Platform-Android-42D6C5?style=flat-square)
![Language](https://img.shields.io/badge/Language-Kotlin-8B6CFF?style=flat-square)
![UI](https://img.shields.io/badge/UI-Jetpack%20Compose-8B6CFF?style=flat-square)

</div>

---

## 项目概览

Android 应用通常以独立任务和窗口为中心。One Step 尝试将多个应用组织进一个可持续管理的工作区：由宿主应用管理窗口槽位，通过 Hosting 模块承载目标应用显示，并在工作区内协调触控、焦点与内容流转。

> **项目状态**：本文档根据仓库源码静态整理。未执行的构建、测试或设备验证不会被表述为已验证事实。

## 核心能力

| 能力 | 实现方向 |
|---|---|
| 多应用工作区 | 以 Slot 为管理单元，维护目标应用、显示参数与 Surface 状态 |
| Virtual Display | Hosting 模块创建、更新和释放显示承载资源 |
| 多点触控转发 | 输入校验、pointer 状态跟踪与事件注入 |
| 内容传递 | 识别图片/文件内容，解析拖放目标并构造目标显示命令 |
| ADB / Shizuku | 提供系统能力门控、无线 ADB 服务发现与连接路径 |
| 资源管理 | Live Slot 预算控制，回收非保护槽位的显示资源 |

## 系统架构

<img src="docs/images/architecture.svg" width="100%" alt="One Step architecture overview">

```mermaid
flowchart TB
  U["用户交互"] --> A[":app · 工作区 UI"]
  A --> S["Slot / Transfer 状态"]
  S --> C["VdHostController / ShellPort"]
  C --> H[":hosting · HostShellService"]
  H --> V["Virtual Display / Surface"]
  H --> I["触控校验与事件注入"]
  A --> P["Shizuku / Wireless ADB"]
  P --> C
```

### 模块职责

| 模块 | 职责 |
|---|---|
| `:app` | 应用入口、Compose 工作区 UI、Slot 展示与状态、拖放和内容传递 |
| `:hosting` | 宿主服务、显示槽位生命周期、Surface 管理、触控注入及资源释放 |

`:hosting` 当前是由 `:app` 引用的 Android library module，不应被理解为已稳定承诺兼容性的通用 SDK。

## Slot 生命周期

```mermaid
stateDiagram-v2
  [*] --> Idle
  Idle --> Starting: 请求显示
  Starting --> Live: 显示资源就绪
  Starting --> Failed: 重试耗尽
  Live --> Idle: 预算回收
  Live --> Releasing: 关闭
  Idle --> Releasing: 关闭
  Releasing --> [*]
```

## 项目结构

```text
.
├── app/                    # Android 主应用与工作区 UI
├── hosting/                # 显示承载与宿主服务
├── docs/
│   ├── README.md
│   ├── ARCHITECTURE.md
│   ├── VIRTUAL_DISPLAY.md
│   ├── INPUT_PIPELINE.md
│   ├── MULTITASKING.md
│   ├── ADB_SETUP.md
│   └── images/
├── CONTRIBUTING.md
└── CHANGELOG.md
```

## 构建与运行

```bash
git clone https://github.com/LiuYang-Y/one-step.git
cd one-step
./gradlew :app:assembleDebug
```

构建结果取决于仓库当前 Gradle Wrapper、Android Gradle Plugin、SDK 和本机环境；此处命令不代表本次文档整理已执行构建验证。

## 技术文档

- [总体架构](docs/ARCHITECTURE.md)
- [Virtual Display 与资源生命周期](docs/VIRTUAL_DISPLAY.md)
- [输入管线](docs/INPUT_PIPELINE.md)
- [多任务与内容传递](docs/MULTITASKING.md)
- [ADB / Shizuku](docs/ADB_SETUP.md)
- [贡献指南](CONTRIBUTING.md)
- [变更记录](CHANGELOG.md)

## 截图与演示

请使用真实设备截图补充产品界面，不要将概念图或架构图当作真实运行截图。素材命名建议见 [截图素材说明](docs/images/SCREENSHOTS.md)。

## 当前边界与待验证事项

- 不同 Android 版本和厂商 ROM 对 Virtual Display、后台启动及输入注入的限制需要逐设备验证。
- Slot 重建与资源回收逻辑需要压力场景测试支撑。
- 输入事件清理逻辑不能替代真实设备上的多指、快速切换和异常中断测试。
- 无线 ADB 服务发现与连接流程需要在不同网络环境验证。
- 不对所有设备兼容性、固定帧率或内存指标作未经验证的承诺。

<div align="center">**One Step — 多窗口，不止于切换。**</div>
