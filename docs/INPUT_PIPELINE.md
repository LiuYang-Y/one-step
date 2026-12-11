# 03 / 输入管线

> **Input Pipeline** · 多点触控、事件校验与注入

## 处理目标

输入事件需要关联到正确的显示目标。项目输入路径包含参数校验、触控状态跟踪和异常事件清理。

## 关键实现

- `HostShellService.injectMultiTouchEvent(...)`：校验 Display 与 Pointer 数组；在 `ACTION_DOWN` 时确保焦点；调用 `touchSanitizer.sanitizeWithTrace(...)`；再执行后续注入。
- `TouchStreamSanitizer`：跟踪每个 Display 的 pointer 状态，处理异常或不完整事件序列。
- `VdHostService.injectSlotMultiTouch(...)`：校验 Slot、Display 和 pointer count 等信息，再转发触控请求。

## 事件处理概览

```mermaid
flowchart TD
 A["工作区触控输入"] --> B["定位目标 Slot / Display"]
 B --> C["参数与数组校验"]
 C --> D{"参数有效？"}
 D -->|否| X["拒绝 / 返回失败"]
 D -->|是| E["ACTION_DOWN 焦点处理"]
 E --> F["TouchStreamSanitizer"]
 F --> G["注入目标 Display"]
 G --> H["更新 / 清理触控状态"]
```

## 验证矩阵

| 场景 | 需要观察的结果 |
|---|---|
| 单指按下、移动、抬起 | 目标应用收到连续事件 |
| 多指加入与退出 | Pointer 状态保持一致 |
| 快速切换目标 Slot | 事件不串到其他 Display |
| 窗口中途失活 | 旧触控状态能被清理 |
| 注入参数异常 | 请求被安全拒绝 |
| 服务释放资源 | Sanitizer 状态同步清理 |

源码中存在多点触控状态处理，不等于已证明支持某个固定手指数，也不等于所有应用都能正确响应。需要在目标设备与实际应用中验证。

[← 文档导航](README.md) · [← Virtual Display](VIRTUAL_DISPLAY.md) · [下一篇：多任务与传递 →](MULTITASKING.md)
