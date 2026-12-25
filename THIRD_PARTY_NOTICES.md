# 第三方声明

- LawQ 部分检索辅助函数，Copyright (c) 2026 thu-lawyer，MIT，见 licenses/R01.txt。适配仅用于后端。
- LexRAG 标点表与匹配思路，Apache 2.0，见 licenses/R09.txt。已将匹配修改为保留原始位置并要求完整条文。
- PaddleOCR Android SDK，Copyright (c) 2026 PaddlePaddle Authors，Apache 2.0，见 licenses/R05.txt，源文件保留原头部。构建配置由明路项目提供。PP-OCRv5 mobile ONNX 检测、识别模型及配置来自 PaddlePaddle。
- ONNX Runtime Android 1.21.1，Copyright (c) Microsoft Corporation，MIT，见 licenses/ONNXRuntime.txt 与 licenses/ONNX-ThirdParty.txt。
- OpenCV Android 4.12.0，Apache 2.0，见 licenses/OpenCV.txt。
- AndroidX、Compose、Room、Kotlin、KSP、OkHttp、Gson 等二进制依赖见 android 下的 Gradle 声明。图形依据启动包参考设计重绘，使用系统字形。Gradle Wrapper 随源码交付。
- Python 服务依赖以 backend/requirements.txt 锁定，Python 环境和安装包不随源码分发。正式分发前仍应对完整传递依赖、模型、数据与声明做许可证复审。
