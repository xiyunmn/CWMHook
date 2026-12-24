# CWMHook

CWMHook 是一款为刺猬猫阅读设计的 LSPosed 增强模块，提供书架搜索、阅读界面定制和自动签到等功能。

**适配刺猬猫阅读 2.9.371**，需使用支持 libxposed API 102 的 LSPosed。

[下载模块](https://github.com/Xposed-Modules-Repo/com.xiyunmn.cwmhook/releases) · [反馈问题](https://github.com/xiyunmn/CWMHook/issues)

## 安装与设置

1. 安装 CWMHook，在 LSPosed 中启用模块，作用域选择「刺猬猫阅读」。
2. 强制停止刺猬猫阅读后重新打开。
3. 在书架页或阅读页，**长按右上角的「更多」（···）** 进入模块设置。
4. 调整选项后点击「保存并应用」。更改启动设置后，点击「保存并重启」。

## 主要功能

| 功能 | 说明 |
| --- | --- |
| 书架搜索 | 按书名或作者跨分组搜索本机书架，按分组和标签筛选结果。 |
| 作品标签 | 在当前标签下搜索作品，在书籍详情页的目录下方查看标签。 |
| 阅读背景 | 为日间和夜间分别设置纯色或图片背景，支持裁剪、旋转和镜像。 |
| 字体与插图 | 导入和管理本地字体，将正文插图保存到相册。 |
| 界面定制 | 让状态栏跟随页面配色，开启详情页模糊顶栏，隐藏书架续读卡片。 |
| 底栏设置 | 调整底栏标签的顺序和显隐，分别预览和设置主界面、详情页及目录页的悬浮底栏。 |
| 启动与签到 | 设置默认启动页、跳过开屏广告、开启每日自动签到。 |
| 个人章节导出 | 按卷或章节选择内容，保存为 EPUB 或 TXT。 |

在「调试与关于」中连续点击「版本」5 次可显示「数据与实验」。个人章节导出需要 Root 框架支持。

## 问题反馈

如无法进入设置，请检查模块是否启用、作用域是否正确。单项功能异常时，可在「调试与关于」中查看「功能安装诊断」。

请在反馈中注明刺猬猫阅读、CWMHook、Android 和 LSPosed 的版本，说明操作步骤和实际现象。提交截图或日志前，请遮盖个人信息。[提交问题](https://github.com/xiyunmn/CWMHook/issues)

## 使用与版权说明

CWMHook 是独立开发的非官方模块，与刺猬猫阅读及其运营方无关。项目仅供学习、技术研究和个人设备功能增强使用。使用前请自行评估应用异常、数据损坏和账号风险，并备份重要数据。

章节导出仅限本人已合法取得阅读权限或已合法缓存的内容，供个人临时备份、离线阅读和数据迁移。购买、订阅和章节权限由刺猬猫阅读校验。禁止传播、共享、售卖或制作盗版资源。请在导出后 **24 小时内删除相关文件**，长期阅读请通过官方渠道使用正版内容。使用者须遵守适用法律法规和平台规则，并对不当使用造成的后果负责。

## 致谢与许可

悬浮底栏的绘制与动效参考或改编自 [ForbidAd4TieBa](https://github.com/aikavvak12una/ForbidAd4TieBa)、[miuix](https://github.com/compose-miuix-ui/miuix)、[AndroidLiquidGlass](https://github.com/Kyant0/AndroidLiquidGlass)、[KernelSU](https://github.com/tiann/KernelSU) 和 [WeChat-LiquidGlass](https://github.com/liuran001/WeChat-LiquidGlass)。感谢各项目的作者与贡献者。

Copyright © 2026 xiyunmn。项目自有代码和素材采用 GPL-3.0-only 许可。分发或修改时请遵守许可条款，向接收者提供相应源代码与相同的许可权利。刺猬猫阅读、导出内容及其他第三方作品的权利归各自权利人所有。[开源许可](LICENSE) · [第三方代码声明](app/src/main/resources/licenses/glass-notices.txt)
