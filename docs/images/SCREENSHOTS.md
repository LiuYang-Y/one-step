# 产品截图素材说明

`one-step-banner.svg`、`architecture.svg` 和 `social-preview.*` 是文档视觉素材，**不是** One Step 的真实运行截图。

## 添加真机截图（3 步）

1. 把图片放进本目录（`docs/images/`），文件名如下：

   | 文件名 | 建议内容 |
   |---|---|
   | `workspace.png` | 工作区主界面 |
   | `multitasking.png` | 多应用并排展示 |
   | `transfer.gif` | 一次完整的内容拖放演示 |

2. 打开根目录的 `README.md` 和 `README.en.md`，找到 `截图 / 演示区` 注释块（紧跟在第一条 `---` 分隔线后面），删除它**开头的注释起始符**和**末尾的注释结束符**，其余内容保留。
3. 提交并推送。同时把 README 末尾 Roadmap 里的「补充真机截图与演示 GIF」勾选为 `[x]`。

> 图片文件名不同也没关系，改注释块里 `src="..."` 的路径即可。

## 截图建议

- 竖屏截图宽度建议 1080 px 左右；GIF 建议控制在 5 MB 以内，时长 10 秒上下。
- 来自真实运行版本。
- 提交前检查是否包含通知栏内容、账号、文件名、配对码等个人信息。

## 设置 GitHub 社交预览图

`social-preview.png`（1280×640）用于链接分享卡片：

仓库页 → **Settings** → **General** → **Social preview** → **Edit** → **Upload an image…** → 选择 `docs/images/social-preview.png`。

社交预览图需要在网页端手动上传，推送文件本身不会自动生效。
