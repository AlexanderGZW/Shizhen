# 拾帧 iPhone v0.9.4

[Windows 签名助手与 TestFlight 分步教程](TestFlight.md)

这是 iOS 16 及以上的原生 UIKit 工程，使用 .NET 10 for iOS，兼容 Windows v0.9.3。不需要修改现有电脑图库、Android 客户端或家庭备份配对。此分支只实现前台原片互传。尚未完成实体 iPhone 验证、商用签名和上架准备。

## 版本边界

| 构建配置 | Bundle ID | 桌面名称 | 允许的目标 |
|---|---|---|---|
| Beta（默认） | `app.shizhen.lan.beta` | 拾帧 Beta，黄色角标 | 模拟器和独立 TestFlight 内测 |
| Store | `app.shizhen.lan.ios` | 拾帧 | 仅模拟器，正式团队尚未配置 |

两个渠道共用源码，分别使用 bin/Beta、bin/Store 和相应的 obj 目录。真实设备签名只接受 Beta。构建开始、签名、IPA 检查和应用启动均核对渠道。不使用 App Groups、iCloud 容器或跨应用钥匙串组。此分支不含商用账号、商用密钥或正式上传任务。后续商用应使用自己长期控制的独立团队，在受保护的发布分支和新环境完成签名评审，保留现有 Beta 执行范围和限制。工程中的商用 ID 尚未向 Apple 注册或预留。

导出与导入只迁移可识别、已完成的原片。app 的身份、权限、半成品、配对状态和密钥均留在原容器内。导出结果是明文原片与 SHA-256 清单，摘要用于校验完整性，不能认证来源。仅导入自己掌管的目录。详见 [迁移与退出](TestFlight.md#exit-beta)。

## 局域网互传

1. 电脑和手机连接同一个可信局域网。电脑「手机互联」选择接收原片（SZ6）或恢复原片到手机（SZ11）。旧版电脑提示中的「安卓版」也可用本客户端完成这两项操作。
2. 手机上扫码或手动粘贴完整配对串，允许访问本地网络。扫码仅需相机权限。匹配电脑临时证书后连接，配对串只保存在内存。请勿向他人转发。
3. 发送时从「照片」或「文件」多选。照片可授予有限访问权限，单次最多选 200 张，读取可访问的本地静态原始资源。照片库中仅存 iCloud 的文件需自行先下载。文件选择器可能通过所选文件提供商下载文件。Live Photo 只传静态主图，RAW + JPG 的另一份资源、视频与编辑版本暂不包含。原始文件可能含有 GPS 等信息。
4. 恢复时从电脑授权清单勾选，支持批量恢复、单张最大 200 MiB。同目录按 SHA-256 判断相同内容，已有文件跳过，同名不同内容自动编号。可在「文件 → 我的 iPhone → 拾帧 Beta → 拾帧恢复」查看。恢复结果没有自动导入照片图库。卸载 App 前请把需要的文件另存到其他目录。
5. 请保持前台，暂停后可再次发送或恢复。若应用已退出或会话过期，先在电脑停止旧共享并重新授权。恢复按原始内容摘要自动预选已有断点的文件，尚未开始的文件需要重新勾选。发送时重新选取同一批原片。完成后断开连接。
6. 传输使用临时 TLS 证书指纹校验。上传由电脑核对整张文件摘要，恢复时另核对分块、断点前缀与成品。恢复失败请检查电脑授权、文件可用性和两端空间。清除下载断点只移除应用私有的未完成下载。

## 本地构建与检查

- Mac 选用 Xcode 26.3、.NET SDK 10.0.202 和匹配的 iOS 工作负载，参见 [Microsoft 版本配套说明](https://github.com/dotnet/macios/releases/tag/dotnet-10.0.1xx-xcode26.2-10233)。在 ios 目录执行以下命令。Intel Mac 使用 iossimulator-x64。

```sh
dotnet workload install ios --version 10.0.202
dotnet build Shizhen.csproj -p:ShizhenChannel=Beta -f net10.0-ios -r iossimulator-arm64 -c Debug
dotnet build Shizhen.csproj -p:ShizhenChannel=Store -f net10.0-ios -r iossimulator-arm64 -c Debug
```

- GitHub Actions 在 ios/iphone-preview 分支的推送提交标题含有 `[ios-check]` 时运行。工作流进入默认分支后也可以手动运行。两个版本均构建模拟器应用，在有 iPhone 运行时的机器上验证并装、两个数据目录和启动状态。无需证书。产物不能直接装到 iPhone。
- Beta 真机内测使用分发证书与精确的描述文件。使用 [Apple Developer Program](https://developer.apple.com/help/account/membership/programs-overview/) 和 [TestFlight](https://developer.apple.com/testflight/)。请勿向仓库提交任何密钥或描述文件。
- 在仓库根目录运行 `python tests/ios_channels.py`、`python tests/testflight.py` 分别验证构建模式和签名策略。Windows 下用 .NET 8 SDK 和 PowerShell 在仓库根目录执行 `./tests/iphone.ps1`。隔离测试通过回环接口启动实际 Windows 服务，使用 iOS 同一套 C# 传输代码验证 TLS、去重、断点和损坏恢复。默认使用合成字节。可设置 SHIZHEN_HEIC_SAMPLE 与 SHIZHEN_CR2_SAMPLE 环境变量为本机测试文件绝对路径。此测试不包含 iOS 系统权限、相机和文件提供商。
