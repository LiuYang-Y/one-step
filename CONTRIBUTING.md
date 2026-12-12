# Contributing to One Step · 贡献指南

**简体中文** · [English](#english)

感谢关注 One Step。项目涉及 Android 显示、输入和系统授权路径，提交改动时请提供可复现信息。

## 🐛 提交 Issue

请使用 [Issue 模板](https://github.com/LiuYang-Y/one-step/issues/new/choose)，并尽量包含：

- 设备型号、Android 版本
- One Step 版本或 commit
- 授权方式（Shizuku / 无线 ADB / 其他）
- 复现步骤、预期与实际结果
- 必要日志（**注意遮挡配对码、设备标识等个人信息**）

## 🔧 提交 Pull Request

- 尽量保持改动范围单一。
- 说明改动涉及 `:app`、`:hosting` 或两者。
- 涉及 Slot 生命周期时，说明创建、重建、关闭和资源回收行为。
- 涉及输入事件时，说明异常序列和多指场景如何处理。
- 涉及系统授权时，说明前置条件及失败路径。

## ✅ 验证清单

- [ ] Gradle 构建通过
- [ ] 相关单元测试通过（如有）
- [ ] 在目标 Android 设备上完成基本验证
- [ ] 检查服务退出与资源释放
- [ ] 更新受影响的技术文档
- [ ] 未加入密钥、配对码或个人设备信息

## 🧰 本地开发

```bash
./gradlew :app:assembleDebug     # 构建 Debug APK
./gradlew testDebugUnitTest      # 运行单元测试
```

环境要求见 [README](README.md#-快速开始)。技术文档入口：[docs/](docs/README.md)。

## 📄 许可证

仓库是否采用以及采用何种开源许可证，应以仓库根目录正式 LICENSE 文件为准。贡献者不应自行假定项目许可范围。

---

## English

Thanks for your interest in One Step. The project touches Android display, input and system authorization paths, so please include reproducible details with your changes.

### Filing an issue

Please use the [issue templates](https://github.com/LiuYang-Y/one-step/issues/new/choose) and include: device model, Android version, One Step version or commit, authorization method (Shizuku / wireless ADB / other), reproduction steps, expected vs. actual behavior, and relevant logs (**redact pairing codes, device identifiers and other personal information**).

### Submitting a pull request

- Keep changes focused.
- State whether the change touches `:app`, `:hosting` or both.
- For Slot lifecycle changes, describe creation, rebuild, close and resource-reclamation behavior.
- For input events, describe how abnormal sequences and multi-finger cases are handled.
- For system authorization, describe preconditions and failure paths.

### Checklist

- [ ] Gradle build passes
- [ ] Relevant unit tests pass (if any)
- [ ] Basic verification on a target Android device
- [ ] Service shutdown and resource release checked
- [ ] Affected technical docs updated
- [ ] No secrets, pairing codes or personal device information included

### Local development

```bash
./gradlew :app:assembleDebug
./gradlew testDebugUnitTest
```

See the [README](README.en.md#-quick-start) for requirements.

### License

Whether the repository uses an open-source license, and which one, is determined by the official LICENSE file in the repository root. Contributors should not assume the project's license scope on their own.
