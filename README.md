# 📱 文件管理助手

### 文件管理助手 — 安卓手机上一站式文件管理与深度清理工具

[![License](https://img.shields.io/badge/License-%E9%9D%9E%E5%95%86%E4%B8%9A%20%E7%A6%81%E7%94%A8-orange.svg?style=flat-square)](LICENSE) [![Kotlin](https://img.shields.io/badge/Kotlin-1.9%2B-A97BFF.svg?style=flat-square&logo=kotlin&logoColor=white)](https://kotlinlang.org) [![Jetpack Compose](https://img.shields.io/badge/UI-Jetpack%20Compose-4285F4.svg?style=flat-square&logo=android&logoColor=white)](https://developer.android.com/jetpack/compose) [![Platform](https://img.shields.io/badge/Platform-Android%208.0%2B-3DDC84.svg?style=flat-square&logo=android&logoColor=white)](https://www.android.com) [![Version](https://img.shields.io/badge/Version-4.18-blue.svg?style=flat-square)](https://github.com/yosei-restart/XiaoyuFileAssistant/releases)

**全盘扫描 · 毫秒级首屏 · 私有目录深挖 · PC 互传**

[功能特性](#-功能特性) · [快速开始](#-快速开始) · [扫描机制](#-扫描机制) · [配置说明](#️-配置说明) · [目录结构](#-目录结构) · [许可证](#-许可证)

---

## 📖 项目简介

**文件管理助手** 是一款运行于**安卓设备**（安卓手机 / 安卓模拟器）上的文件管理应用。它把文件浏览、分类整理、查重分析、回收站、批量操作、压缩解压、安装包管理、局域网 PC 互传，以及借助 Shizuku 深挖微信 / QQ 私有目录等能力整合到一个 App 里，帮你**高效管理手机文件、看清空间占用、秒级找到想要的文件**。

### 💡 为什么选择文件管理助手？

| 传统方式 | 文件管理助手 |
|---|---|
| 系统索引漏文件，新下载的文件找不到 | **系统索引 + 全盘权威补扫**，合并去重不漏项 |
| 微信 / QQ 接收的文件藏在私有目录，看不到 | **Shizuku 授权深挖** `Android/data` 私有目录 |
| 打开一个页面转圈十几秒 | **分级扫描**，首屏毫秒级，后台再补扫 |
| 搜索要等半天，还只搜旧缓存 | **实时流式搜索**：边扫边逐条出结果，带进度条，扫完才完整 |
| 删除后界面不刷新，要手动下拉 | **全局变更通知**，所有文件操作即时刷新 |
| 文件列表不能排序，找文件靠翻 | **7 种排序**（时间 / 名称 / 大小 / 类型），多页面统一 |
| 批量删文件要点几十次 | **长按多选**，删除 / 复制 / 压缩一步到位，删错可从回收站找回 |
| 想把手机文件传到电脑还得找数据线 | **局域网 HTTP 直传**，浏览器打开即访问 |

### 🎯 目标用户

- **普通手机用户**：整理照片 / 视频 / 下载文件，清理重复文件释放空间
- **微信 / QQ 重度用户**：需要找出藏在私有目录里的接收文件
- **追求效率的用户**：对卡顿零容忍，希望打开即见、操作即刷新
- **折腾党 / 安卓爱好者**：希望用 Shizuku 解锁更深的文件访问能力
- **需要在电脑与手机间传文件的用户**：同一 WiFi 下浏览器直访手机文件

---

## ✨ 功能特性

### 📂 文件浏览

**多标签浏览，手势导航，所见即所得**

- 🗂️ **多标签页**：每个标签独立保留浏览位置与前进 / 后退历史，切换不丢上下文
- 👆 **路径手势**：右滑返回上层，无上层时右滑打开侧栏
- ✅ **全选范围安全**：全选严格限定在当前目录，绝不误选全机文件；当前页无可选项目时不会误删
- 🔄 **即时刷新**：删除 / 移动 / 压缩等任何文件变动后当前页自动重扫
- 🔀 **7 种排序**：时间 / 名称 / 大小 / 类型升降序，浏览 / 安装包 / 收藏 / 搜索 / 回收站 5 页统一
- 📊 **耗时诊断**：每个页面显示加载耗时，性能瓶颈一目了然

### 🕒 最新文件

**按时间窗快速定位最近动过的文件**

- 📅 **时间筛选**：今天 / 近 7 天 / 近 30 天 / 全部
- ⚡ **秒级呈现**：首屏走系统索引，毫秒级出结果
- 🔎 **实时流式搜索**：输入关键词即重新全盘扫描，结果逐条追加、带进度条，扫完才完整；连续输入自动防抖、不串台
- ✋ **手动刷新**：本页列表保持静止，只在下拉 / 点刷新 / Shizuku 变化时更新，多选操作不被后台打断

### 🗃 文件分类

**图片 / 视频 / 音频 / 文档 / 压缩包 / 安装包，自动归类**

- 🖼️ **网格多选**：长按进入多选，批量删除 / 复制 / 全选
- 🧹 **返回清理**：退出分类页自动清理多选工具栏，不留残留

### 🔍 搜索 · 查重 · 分析

**全盘搜索，找出重复文件与空间占用**

- 🔎 **全局搜索**：跨目录按文件名查找，可切换 7 种排序
- 👯 **查重**：识别重复文件，辅助清理冗余
- 📈 **存储分析**：直观看到空间被谁占用

### 🗑 回收站与批量操作

**删除可恢复，批量操作带进度**

- ♻️ **回收站**：删除先进回收站，支持单项恢复 / **一键恢复全部** / 彻底删除；**一键清空**（二次确认）
  - **恢复到原位置**：v4.14 起删除的文件会记录原路径，恢复时自动放回原目录；原路径已有同名文件则加序号（如 `名字_1.ext`），**不覆盖**现有文件
  - **老文件回退**：升级前已删除、无路径记录的文件，恢复时统一放到 `Download/文件助手/恢复/`（无法回到原位置）
- 🚪 **侧栏直达**：侧栏新增「回收站」入口，一点即展开
- 📦 **批量操作**：删除（进回收站，可恢复）/ 重命名 / 复制 / 移动 / 压缩，工具栏两行布局不裁切；批量工具栏不提供彻底删除，避免误操作
- ⏳ **进度弹窗**：压缩 / 解压 / 批量删除实时显示进度跑马灯
- 🧹 **垃圾清理**：勾选后即时显示进度遮罩，清理完立刻反馈条数与容量并刷新列表

### ⭐ 收藏 · 书签 · 查看器

**常用路径一步到达，文件就地查看**

- 🔖 **收藏**：收藏 / 取消收藏实时更新，已加书签目录图标实心显示
- 📚 **路径书签**：常用目录一键直达
- 👁️ **内置查看器**：文本 / 图片 / 音视频 / HTML 直接在 App 内打开；PDF / Office 等格式调用系统 App

### 🗜 压缩与解压

**ZIP / RAR / 7Z 通吃，带进度不假死**

- 📦 **多格式**：解压 RAR / 7Z / ZIP，支持多选压缩
- ⏳ **真实进度**：大文件压缩解压显示实时进度，不再像卡死

### 📲 安装包管理

**应用列表与 APK 文件一站式管理**

- 📋 **已安装应用**：查看已安装应用列表
- 📦 **APK 提取 / 扫描**：提取已安装应用 APK，扫描本机安装包文件
- ⚡ **批量删除提速**：安装包删除走大缓冲，不再几分钟卡住

### 🌐 传文件与网络

**不插线，也能在电脑与手机间传文件**

- 🚀 **快传分享**：App 内快速分享文件
- 💻 **PC 访问**：同一 WiFi 下浏览器访问 `http://手机IP:8899`，支持自检与访问范围说明
- ☁️ **网盘入口 / 我的网络**：集成网盘入口与 FTP 客户端

### 🔑 Shizuku 私有目录深挖（可选）

**解锁微信 / QQ 藏在 `Android/data` 里的文件**

- 🔓 **授权即扫**：通过 Shizuku 授权后扫描私有目录
- 🆕 **新文件优先**：按修改时间排序，新下载的压缩包不再被旧文件挤出
- 🧭 **按需开启**：不授权也能用全部常规功能

---

## 🚀 快速开始

### 方式一：直接下载 APK（推荐，零配置）

前往 [Releases](https://github.com/yosei-restart/XiaoyuFileAssistant/releases) 页面下载最新版本的 `FileManagerAssistant_v4.18.apk`，安装到安卓 8.0 以上设备即可使用，**无需额外环境**。

### 方式二：源码构建（可二次开发）

```bash
# 1. 克隆仓库
git clone https://github.com/yosei-restart/XiaoyuFileAssistant.git
cd XiaoyuFileAssistant

# 2. 用 Android Studio 打开，或命令行构建
./gradlew assembleDebug

# 3. 产物路径
app/build/outputs/apk/debug/app-debug.apk
```

> 📖 包名 `com.laoyu.fileassistant`，当前版本 4.18（versionCode 58）
> 🏗️ 需要 JDK 17 + Gradle 8.9 + Android SDK（compileSdk 34）

---

## 🔍 扫描机制

采用**分级扫描**，首屏速度与全盘完整性兼得：

| 级别 | 数据源 | 说明 |
|---|---|---|
| ① 首屏 | MediaStore 系统索引 | 毫秒级，覆盖公共目录 |
| ② 后台补扫 | 文件系统全量遍历 | 权威，补齐索引漏项（索引延迟 / `.nomedia` 等）|
| ③ 可选 | Shizuku 私有目录扫描 | 需用户授权，扫微信 / QQ 的 `Android/data` |

结果合并去重、缓存复用。全量遍历只跳过自身目录 / 回收站 / 应用私有缓存目录，**公共目录（含 `Download/weixin` 等）一律不跳**。

**实时搜索**另走一条流式遍历：输入关键词后重新扫描全机文件系统，边扫边把匹配项逐批推给界面（带进度），扫描完成才显示完整结果；连续输入自动防抖，关键词变化会取消上一轮扫描，避免结果串台。

---

## ⚙️ 配置说明

### Shizuku 授权（可选）

1. 安装 [Shizuku](https://github.com/RikkaApps/Shizuku) 并按其说明启动（adb 或 root 方式）
2. 打开文件管理助手，在 Shizuku 相关入口授权
3. 授权后即可扫描微信 / QQ 的 `Android/data` 私有目录

> 💡 不授权也能正常使用全部常规文件功能；授权只影响私有目录可见性。

### PC 访问

1. 确保手机与电脑处于**同一 WiFi**
2. 在 App 的 PC 访问页查看本机 IP 与端口（默认 `8899`）
3. 电脑浏览器打开 `http://手机IP:8899`
4. 页面内提供**自检按钮**与访问范围说明，连接失败时可先自检

---

## 📁 目录结构

```
文件管理助手/
├── app/
│   ├── build.gradle.kts              # 应用构建配置（版本 / 依赖）
│   └── src/main/
│       ├── AndroidManifest.xml
│       ├── aidl/.../IShellService.aidl
│       ├── java/com/laoyu/fileassistant/
│       │   ├── MainActivity.kt       # 主界面与导航、最新文件页
│       │   ├── Ui.kt                 # Compose 组件、全局状态、通用排序、耗时诊断
│       │   ├── FileRepo.kt           # 文件扫描 / 流式搜索 / 变动 / 归档核心
│       │   ├── ShizukuRepo.kt        # 私有目录扫描
│       │   ├── ShellUserService.kt   # Shell 服务
│       │   ├── ExtraFeatures.kt      # 浏览 / APK / 搜索 / 回收站页面
│       │   ├── ExtraData.kt          # 垃圾清理等数据逻辑
│       │   ├── NewFeatures.kt        # 查重 / 分析等
│       │   ├── DrawerFeatures.kt     # 侧栏 / 收藏页面
│       │   ├── NetCore.kt            # HTTP 服务核心
│       │   ├── NetScreens.kt         # PC 访问 / 网络页面
│       │   └── GifCore.kt            # 视频转 GIF
│       └── res/                      # 图标 / 主题 / 字符串
├── gradle/wrapper/                   # Gradle 包装器（clone 后可直接构建）
├── build.gradle.kts / settings.gradle.kts / gradle.properties
├── gradlew / gradlew.bat
├── .gitignore                        # 排除 APK / 备份 / 缓存 / 本机路径
├── LICENSE                           # PolyForm NC 1.0.0
└── README.md                         # 项目介绍（本文件）
```

---

## 📊 环境要求

| 项目 | 要求 |
|---|---|
| 运行设备 | Android 8.0+（API 26），安卓手机 / 安卓模拟器 |
| 构建环境 | JDK 17 + Gradle 8.9 + Android SDK（compileSdk 34） |
| 可选权限 | Shizuku 授权（扫描微信 / QQ 私有目录） |
| 安装包 | 约 17 MB（以 Releases 实际产物为准） |

---

## 📄 许可证

本项目采用 **[PolyForm Noncommercial License 1.0.0](LICENSE)**（SPDX: `PolyForm-Noncommercial-1.0.0`）——源码可见的**非商业许可，不是 OSI 认证的开源协议**。

- ✅ **免费范围**：个人研究 / 学习 / 娱乐 / 兴趣项目，以及慈善、教育、公共研究、公共安全卫生、环保、政府机关的使用（不论资金来源）
- ❗ **须授权**：公司、企业等以商业利益为目的的组织使用，须事先取得单独书面授权
- 📧 **商用授权联系**：295238021@qq.com

### 第三方依赖

| 依赖 | 许可证 |
|---|---|
| AndroidX / Compose / Material Icons | Apache-2.0 |
| Shizuku API / Provider | Apache-2.0 |
| Apache Commons Compress / Net | Apache-2.0 |
| XZ for Java（`org.tukaani:xz`）| 0BSD |
| Junrar | UnRar License（本项目仅用于解压，不用于开发 RAR 兼容压缩器）|

无 GPL 强传染依赖；各依赖遵守其原许可，本项目许可不改变第三方条款。

---

## 📧 联系方式

- **商用授权**：295238021@qq.com
- **GitHub Issues**：[提交 Issue](https://github.com/yosei-restart/XiaoyuFileAssistant/issues)

---

**文件管理助手** — 让手机文件管理更快、更全、更省心
