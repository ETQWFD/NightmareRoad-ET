# NIGTM 桌面版（4.1.0-desktop.1）

手机版 NightmareRoad-ET 的电脑端实现：Java 手绘手机比例界面 + 官方 `stable-diffusion.cpp` 完整 CPU 引擎（`sd-cli` + `stable-diffusion.dll`）。

## 功能（与手机版主流程对齐）

- **模型**：内置 37 个 CPU 模型（HF / hf-mirror / ModelScope 多源回退、断点续传、safetensors 校验）；支持**本地导入 `.safetensors/.ckpt/.gguf`**、导入/管理 LoRA、Civitai 版本 ID 在线下载（1 字节 Range 源探测，401/429 换源，API Key 只发 civitai.com）、直链下载；自定义模型右键可重命名/删除。
- **生成**：文生图 + **图生图（修图）**，可调重绘强度 `--init-img/--strength`；**LoRA** 通过 `--lora-model-dir` + `<lora:name:weight>` 传入真实引擎；**ControlNet** 可选控制图 + 控制模型 + 控制强度（`--control-net/--control-image/--control-strength`）；画幅 1:1/3:4/4:3/9:16/16:9、512/640/768 清晰度、6 种采样器、步数、CFG、种子、1~4 张连出；实时进度、预览与保存。
- **历史**：每次生成自动保存参数与图片到 `history.json`，支持查看原图、复用全部参数、删除记录/文件；重启不丢失。
- **社区**：图片社区网格、懒加载与本地缓存、模糊保护开关。
- **设置**：三个数据目录、LoRA 目录、临时/缩略图缓存清理、线程数、引擎状态检查（列出真实搜索路径）、公告、检查桌面版更新、开源仓库与官网入口。

## 与手机版的边界

- 电脑版使用 `stable-diffusion.cpp` 完整 CPU 引擎，支持 SD1.5/SDXL safetensors、图生图和 LoRA；手机版里的 **QNN/Hexagon NPU、OpenCL GPU、Anima DiT 单文件、NPU `.mnn` 专属包**没有 Windows 对应实现，模型页 NPU 分组会明确标注“不支持”，不会伪装成 CPU 可跑或假称调用 NPU。
- 手机版网盘、聊天、地图、积分等在线子功能不在桌面引擎范围内；桌面版保留社区、公告、在线模型、历史与设置。

## 构建

需要 JDK 17+：

```bash
javac --release 17 -encoding UTF-8 -d build/classes $(find src/main/java -name '*.java')
jar --create --file build/NIGTM.jar --main-class com.nigtm.desktop.App \
  -C build/classes . -C assets .
```

便携版目录结构（`dist/stage/`）：

```
NIGTM.exe            # launcher.c 编译的 Windows 启动器（内置 JRE）
NIGTM.jar            # 本目录 Java 程序 + assets
version.txt          # 4.1.0-desktop.1
engine/              # 官方 sd-cli.exe + stable-diffusion.dll + ggml*.dll + VC runtime
runtime/             # 内置 JRE 21（Windows）
使用说明.txt
```

解压 `NIGTM-Desktop-4.1.0-Portable.zip` 后直接运行 `NIGTM.exe`。首次启动自动创建 `%APPDATA%\NIGTM\{models,loras,outputs}`。

## 自测

```bash
# Xvfb 离屏渲染五页截图
xvfb-run -a java -Duser.home=/tmp/nigtm_home -jar build/NIGTM.jar --shot /tmp/nigtm_shots

# 核心参数构造（本机无 Windows 时用于验证真实命令行）
# 生成的命令行会包含 --init-img / --strength / --lora-model-dir 与 <lora:name:weight>
```

Windows 未在本次云主机上真机执行 `sd-cli.exe`；便携包打入的是已核对支持 `--init-img/--strength/--lora-model-dir/--control-image` 的官方完整 CPU 引擎。
