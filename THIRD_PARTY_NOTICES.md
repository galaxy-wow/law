# 第三方声明

- LawQ 部分检索辅助函数，Copyright (c) 2026 thu-lawyer，MIT，见 licenses/R01.txt。适配仅用于后端。
- LexRAG 标点表与匹配思路，Apache 2.0，见 licenses/R09.txt。已将匹配修改为保留原始位置并要求完整条文。
- PaddleOCR Android SDK，Copyright (c) 2026 PaddlePaddle Authors，Apache 2.0，见 licenses/R05.txt，源文件保留原头部。构建配置由明路项目提供。PP-OCRv5 mobile ONNX 检测、识别模型及配置来自 PaddlePaddle。
- ONNX Runtime Android 1.21.1，Copyright (c) Microsoft Corporation，MIT，见 licenses/ONNXRuntime.txt 与 licenses/ONNX-ThirdParty.txt。
- OpenCV Android 4.12.0，Apache 2.0，见 licenses/OpenCV.txt。
- AndroidX、Compose、Room、Kotlin、KSP、OkHttp、Gson 等二进制依赖见 android 下的 Gradle 声明。原有工具保留项目图标，聊天界面来源见下文。Gradle Wrapper 随源码交付。
- Python 服务依赖以 backend/requirements.txt 锁定，Python 环境和安装包不随源码分发。正式分发前仍应对完整传递依赖、模型、数据与声明做许可证复审。

## 0.2 新增依赖

- [Mobile Agent](https://github.com/KYRIE66nb/mobile-agent/tree/f4e1a59f7b8b3ce2867c8664d4ad9ff2ee008986) 的部分 Compose 界面、主题和字阶，Apache 2.0。已修改包名、业务、导航、状态与文案。授权在 android/minglu-ui/src/main/assets/licenses/mobile-agent-LICENSE。
- 10 个 Lucide 矢量图标，Lucide ISC 与 Feather MIT，授权在同目录 lucide-LICENSE。
- [FastAPI Users](https://github.com/fastapi-users/fastapi-users) 与 SQLAlchemy 适配器按后端依赖安装。模型由部署者单独配置，不随包分发。
- 上游文件、版本、地址和改动对照见 integration/UPSTREAM.md 及 integration/upstream.json。

## 0.2.1 新增依赖

[python-dotenv](https://github.com/theskumar/python-dotenv) 1.2.2 用于读取后端环境变量，许可见 licenses/python-dotenv-LICENSE。DeepSeek 通过官方 HTTP 接口调用，服务与计费由服务商提供。
