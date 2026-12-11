# 04 / 多任务与内容传递

> **Workspace Flow** · Live Slot、拖放目标与剪贴板

## 工作区呈现

`SlotTransitionEffects.kt` 中的 `UnifiedLiveSlotsLayer(...)` 和 `AnimatedLiveSlotCard(...)` 负责统一 Live Slot 层及卡片转场。UI 卡片存在不意味着底层 Display 一定处于 Live 状态。

## 传递内容识别

`OneStepTransferShelf.kt` 中的 `inferTransferKind(...)` 根据传递内容推断图片或文件类型。`TransferShareReceiverActivity` 接收 `ACTION_SEND` / `ACTION_SEND_MULTIPLE`。

## 拖放目标解析

`resolveTransferDropTarget(...)` 根据拖放坐标解析目标区域，包括 quick app、main slot、side slot 和 top slot。

```mermaid
flowchart TD
 A["接收分享 / 拖放"] --> B["解析内容类型"]
 B --> C["读取落点坐标"]
 C --> D["resolveTransferDropTarget"]
 D --> E{"目标区域"}
 E -->|Quick App| F["快捷应用"]
 E -->|Main Slot| G["主 Slot"]
 E -->|Side Slot| H["侧边 Slot"]
 E -->|Top Slot| I["顶部 Slot"]
 F --> J["执行对应传递流程"]
 G --> J
 H --> J
 I --> J
```

## 目标显示命令与剪贴板

`buildShareToDisplayCommand(...)` 会构造通过 `am start --display ...` 指定显示目标的命令。能否启动目标 Activity 仍取决于系统版本、应用配置、启动限制和授权环境。

剪贴板历史和 `OneStepTransferRepository.MAX_ITEMS` 当前均设置 20 项上限；这是项目实现配置，不代表系统剪贴板的全局历史能力。

[← 文档导航](README.md) · [← 输入管线](INPUT_PIPELINE.md) · [下一篇：ADB / Shizuku →](ADB_SETUP.md)
