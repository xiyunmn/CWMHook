# CWMHook

[![稳定版](https://img.shields.io/github/v/release/Xposed-Modules-Repo/com.xiyunmn.cwmhook?style=flat-square&label=Release)](https://github.com/Xposed-Modules-Repo/com.xiyunmn.cwmhook/releases/latest)
[![下载量](https://img.shields.io/github/downloads/Xposed-Modules-Repo/com.xiyunmn.cwmhook/total?style=flat-square&label=Downloads)](https://github.com/Xposed-Modules-Repo/com.xiyunmn.cwmhook/releases)
[![libxposed API 102](https://img.shields.io/badge/libxposed-API%20102-3DDC84?style=flat-square)](https://github.com/libxposed/api)
[![GPL-3.0-only](https://img.shields.io/badge/License-GPL--3.0--only-blue?style=flat-square)](https://github.com/xiyunmn/CWMHook/blob/main/LICENSE)

CWMHook 是一款为刺猬猫阅读开发的 LSPosed 增强模块。你可以调整底栏和启动页、管理阅读字体，也可以在书架和标签页里更快地找到想读的书。

**[下载稳定版](https://github.com/Xposed-Modules-Repo/com.xiyunmn.cwmhook/releases/latest)** · [查看更新记录](https://github.com/Xposed-Modules-Repo/com.xiyunmn.cwmhook/releases) · [查看源码](https://github.com/xiyunmn/CWMHook) · [反馈问题](https://github.com/xiyunmn/CWMHook/issues)

## 支持范围

| 版本 | 刺猬猫阅读 | 功能说明 |
| --- | --- | --- |
| 当前开发版 | **2.9.371** | 新增书架搜索、标签内搜索、正文图片保存和功能安装诊断 |
| 已发布的稳定版 1.0.1 | 发布时标注为 2.9.362～2.9.367 | 见 [1.0.1 发行说明](https://github.com/Xposed-Modules-Repo/com.xiyunmn.cwmhook/releases/tag/10001-1.0.1) |

需要支持 **libxposed API 102** 的 LSPosed。开发版目前只针对刺猬猫阅读 2.9.371 适配。上方稳定版下载链接指向已发布的安装包。

## 安装与设置

1. 安装 CWMHook，在 LSPosed 中启用模块，确认作用域为「刺猬猫阅读」（`com.kuangxiangciweimao.novel`）。
2. 强制停止刺猬猫阅读，再重新打开。
3. 在书架页或阅读页，**长按右上角的「更多」（···）**，进入模块设置。
4. 按需开启功能，点击「保存并应用」。调整启动相关选项后，可点「保存并重启」。

模块设置集成在刺猬猫阅读内，桌面没有独立入口。在「关于」中连续点击「版本」5 次可解锁隐藏功能。部分功能需要 Root 框架支持。

## 可以做什么

| 功能 | 用法 |
| --- | --- |
| 界面定制 | 让状态栏跟随页面和日夜模式，调整底栏顺序、隐藏不常用的标签页或书架续读卡片。 |
| 液态玻璃悬浮底栏 | 分别设置主界面、书籍详情和目录页。Android 13 及以上支持完整玻璃效果，较早系统使用半透明样式。 |
| 阅读字体 | 导入本地字体，在阅读页选择、排序或删除已导入的字体。 |
| 启动与签到 | 设置默认打开的页面，按需开启启动优化、自动签到，或在设置里手动签到。 |
| 个人章节导出 | 在支持的环境中，按卷或章节选择内容，保存为 TXT 或 EPUB。 |

### 开发版新增功能

以下三项默认关闭。请在模块设置的「阅读」分组中打开对应开关并保存。

- **书架搜索**　点书架上方的「搜书架」，输入书名或作者。可以多选分组和标签，结果会同时满足所选标签。搜索范围为已同步到本机的书籍，部分书籍可能缺少本地标签。
- **标签内搜索**　在支持的标签页点「标签内搜索」，输入关键词，查看带有当前标签筛选条件的结果。原有标签排行仍可使用。
- **正文图片保存**　点开正文中的图片，在横屏或竖屏查看页点「保存」，然后到系统相册查看。

## 排查与反馈

**长按「更多」没有反应？** 先检查模块是否启用、作用域是否正确，再核对刺猬猫阅读和框架版本。更新模块后若功能没有生效，请重新启动刺猬猫阅读。

**只有某项功能异常？** 开发版可在「调试 → 功能安装诊断」查看结果。反馈时请附刺猬猫阅读、CWMHook、Android 和 LSPosed 的版本，说明从哪个页面进入、做了什么、实际出现什么现象。截图和日志请先遮去账号等个人信息。[提交问题](https://github.com/xiyunmn/CWMHook/issues)

## 使用与版权说明

CWMHook 是独立开发的非官方模块，与刺猬猫阅读及其运营方无关。项目仅供学习、技术研究和个人设备功能增强使用。使用模块可能导致应用异常、功能失效、数据损坏或账号风险，请自行评估并做好数据备份。

章节导出仅限本人已合法取得阅读权限或已合法缓存的内容，供个人临时收藏、离线阅读和数据迁移。购买、订阅和章节权限仍由刺猬猫阅读校验。禁止传播、共享、售卖或制作盗版资源。请在导出后 **24 小时内删除相关文件**，长期阅读请通过官方渠道购买和使用正版内容。使用者应遵守适用法律法规和平台规则，并对不当使用造成的后果负责。

## 致谢与许可

液态玻璃底栏参考或改编了以下项目的实现，感谢原作者和贡献者。

- [ForbidAd4TieBa](https://github.com/aikavvak12una/ForbidAd4TieBa) 提供了玻璃材质分层、折射和液滴交互的参考。
- [compose-miuix-ui / miuix](https://github.com/compose-miuix-ui/miuix) 提供了高光着色器和重力感应光照的参考。
- [KernelSU](https://github.com/tiann/KernelSU) 与 [Kyant0](https://github.com/Kyant0) 提供了悬浮底栏、透镜高光及弹簧动效的参考。
- [WeChat-LiquidGlass](https://github.com/liuran001/WeChat-LiquidGlass) 提供了弹簧积分与液滴光学的参考。

Copyright © 2026 xiyunmn。项目自有代码和素材采用 GPL-3.0-only 许可。分发或修改时请遵守许可条款，向接收者提供相应源代码与相同的许可权利。刺猬猫阅读、导出内容和其他第三方作品的权利归各自权利人所有。[开源许可](https://github.com/xiyunmn/CWMHook/blob/main/LICENSE) · [第三方代码声明](https://github.com/xiyunmn/CWMHook/blob/main/app/src/main/resources/licenses/glass-notices.txt)
