# 第三方组件与资源

[MIT 许可证](LICENSE)适用于 Phosmesh 自有源码。第三方文件、模型和依赖保留各自的许可与版权声明。

| 文件或组件 | 来源及许可 |
| --- | --- |
| [kotlin](kotlin)、[kotlin.bat](kotlin.bat) | Copyright 2000-2026 JetBrains s.r.o. and contributors. [Apache License 2.0](LICENSES/Apache-2.0.txt) |
| Rust 依赖 | [Cargo.lock](Cargo.lock) 固定版本与来源。使用 cargo deny --locked check 检查[许可策略](deny.toml)及安全公告。 |
| Android 依赖及中文 OCR | 版本见 [app 清单](apps/android/app/module.yaml)和[依赖说明](docs/engineering/dependencies.md)。离线中文识别包含 Google ML Kit 模型，适用 [ML Kit 条款](https://developers.google.com/ml-kit/terms)。 |

## 点阵字库与声音

- [dot_font_12.bin 和 dot_font_16.bin](apps/android/app/res/raw) 基于 Haoyu Qiu 的 [Vonwaon Bitmap Font 1.02](https://timothyqiu.itch.io/vonwaon-bitmap)，按 12 和 16 像素字形转换为应用位图表，部分字形有调整，绘制为圆点。上游采用 [CC0 1.0](LICENSES/CC0-1.0.txt)，保留[原始许可说明](LICENSES/Vonwaon.txt)。
- 当前 ruler_tick_normal.wav 和 ruler_tick_accent.wav 由项目的 [Python 脚本](scripts/generate_ruler_ticks.py)使用衰减振荡与伪随机噪声合成，无外部采样。自有脚本和生成的两段声音采用 MIT 许可。

发布 APK 时应按实际打包的组件附带所需的版权声明与许可文本。Rust 依赖检查仅覆盖 Cargo 依赖。
