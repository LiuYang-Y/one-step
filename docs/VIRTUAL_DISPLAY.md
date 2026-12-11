# 02 / Virtual Display

> **Display Runtime** · Slot、Display、Surface 与资源预算

## Slot 是什么

Slot 是工作区中的显示承载单元，关联目标应用、显示参数和 Surface 状态。UI 层负责呈现卡片与布局，Hosting 层负责显示资源的创建、更新和释放。

## 核心实现位置

`hosting/.../VdHostService.kt`

- `openOrUpdateSlot(...)`：管理 Slot、目标 App、比例和 viewport。
- `attachSlotSurface(...)`：处理 Surface、Surface token 与活跃时间，并区分 shell-owned display 和本地 VirtualDisplay 路径。
- `startOrRebuildSlot(...)`：执行启动或重建，包含有限次数尝试、旧任务取消、延迟重试和失败状态处理。
- `enforceLiveSlotBudget(...)`：根据 Live Slot 预算选择可回收对象。

## 资源预算策略

当 Live Display 数量超过 `MAX_LIVE_SLOTS` 时，服务从非保护 Slot 中选择候选项。选择会参考 Surface 是否存在及 `lastActiveAt` 等活跃信息；被回收的 Slot 可转入 idle / hibernated 状态。

```mermaid
flowchart TD
 A["请求启动 / 更新 Slot"] --> B["检查 Live Slot 预算"]
 B --> C{"是否超出预算？"}
 C -->|否| D["继续启动或更新"]
 C -->|是| E["筛选非保护 Slot"]
 E --> F["按 Surface / 活跃时间选择候选"]
 F --> G["释放候选 Display"]
 G --> H["候选 Slot 转为 idle / hibernated"]
 H --> D
```

## 测试建议

- 连续创建、关闭多个 Slot，观察资源是否回收。
- 快速切换前后台，观察 Surface 重连与重建。
- 屏幕旋转、分屏和尺寸变化后检查 viewport。
- Live Slot 接近预算时持续切换活跃目标。
- 模拟目标应用启动失败，确认有限重试后进入可识别失败状态。

> 不对固定 Slot 数量或性能作未经验证的承诺。

[← 文档导航](README.md) · [← 总体架构](ARCHITECTURE.md) · [下一篇：输入管线 →](INPUT_PIPELINE.md)
