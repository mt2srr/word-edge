# 点词

点词是一个安卓屏幕取词工具。点屏幕边缘的 **Aa**，再点高亮的英文单词，即可查看音标和词义。支持四级、六级和考研词书、间隔复习、拼写练习，以及设备之间的蓝牙学习记录同步。

## 在手机上使用

1. 在 Android 11 或更新版本安装 APK。
2. 打开点词，进入 **开启无障碍服务**，开启 **点词 · 侧边取词**。
3. 在其他应用里点 **Aa**，再点一个高亮单词。按住 **Aa** 可拖动按钮。释义卡片显示词书归属和今日学习状态，可选择 **加入今日学习** 或 **暂不加入**。
4. 在首页或 **背单词** 页点 **输入单词**。提交英文词或短语后会查词、收藏，并加入当天学习与后续复习。
5. 点释义卡片里的 **去豆包讲解**，或在点词首页开启 **选词后打开豆包**。开启后会在学习选择完成时交接。豆包需要手动粘贴时，点词会复制讲解问题并打开豆包。

从 **生词本 → 每日记录** 点开日期，可查看去重后的新学、复习、历史未分类词条，以及作答次数和各题型表现。每次主动查词累计一次，同一天的多次作答分别保存，学习词数按词条去重。

首页的 **豆包提示词** 可以修改默认模板。在模板中写 {word} 可以指定单词放在哪里，省略时会把单词附在末尾。释义卡片里的 **编辑提问** 用于修改本次带到豆包的问题。

如果系统提示无障碍服务受限，在系统的点词应用信息页中点右上角菜单，选择 **允许受限设置**，再返回无障碍设置。 [Android 帮助](https://support.google.com/android/answer/12623953?hl=zh-Hans)

点词只在点击侧边按钮时截图。截图仅在本次选词期间留在内存中，识别和查词在本机完成。需要豆包讲解时，点词只传递由所选单词生成的问题。

## 每日背词

首页进入 **背单词**，选四级、六级或考研词书，设置每日新词数、复习量和混排方式。默认每天 20 个新词和 40 项到期复习，按 1∶2 混排。手动录入和取词确认加入的新词计入全局额度，切换词书时共享学习进度。

先回想词义，再选 **我认识**、**模糊** 或 **不认识**。也可分步查看线索和释义。提交后会显示反馈、记忆阶段和下次复习时间。调度使用 Java FSRS 1.0.0 的默认模型参数，默认目标保持率 90%，初学步骤为 1 和 10 分钟，遗忘后的重学步骤为 10 分钟。跨至少三个日期独立回忆成功且计算间隔达到 30 天的词会显示为 **长期巩固**。 [Java FSRS 1.0.0](https://github.com/open-spaced-repetition/java-fsrs/releases/tag/v1.0.0)

四级 3,846 词、六级 5,406 词和考研 4,801 词均已内置，可离线使用。词表从 ECDICT 的考试标签提取，按语料频次排序。许可文本随应用提供。 [ECDICT 源词表](https://github.com/skywind3000/ECDICT/blob/9c46923fb81a2eb6c264a3a1689562ea7bc56b6a/ecdict.csv) · [MIT 许可](https://github.com/skywind3000/ECDICT/blob/master/LICENSE)

## 按日期练习

进入 **背单词 → 拼写练习**，选择日期和 **全部**、**新学**、**复习** 或 **历史未分类**，再选择看义拼写、听音选义、听音拼写或例句填空。答题后会保存正确、错误、提示完成或查看答案。例句题只为有对应例句的词出题。

背单词时在卡片上向左滑，或点 **左滑拼写**，可以练习当前单词的拼写。点 **返回背词** 回到当前卡片。向右滑可回看本轮的上一个词，之前提交的反馈和复习日期会保留。

发音支持 Wikimedia Commons 真人录音和 Android 系统朗读。在 **语音设置** 可选择音源、口音和速度，也可下载词书录音包。听音题支持正常播放、慢速和重播。 [Android TextToSpeech](https://developer.android.com/reference/android/speech/tts/TextToSpeech)

## 从源码构建

用 Android Studio 打开本目录，或在配置好 JDK 17 和 Android SDK 35 后运行以下命令。

```powershell
.\gradlew.bat :app:assembleDebug :app:testDebugUnitTest :app:lintDebug
```

APK 位于 `app/build/outputs/apk/debug/app-debug.apk`。

词典由 ECDICT 生成，数据库已随源码提供。需要替换词库时，将 ECDICT 的 `ecdict.csv` 传给 `python tools/build_dictionary.py ecdict.csv`，然后重新构建。发布词库更新时同步变更词库文件名和代码中的版本。 [ECDICT](https://github.com/skywind3000/ECDICT)

更新备考词书时，运行 `python tools/build_exam_books.py ecdict.csv`，并在词书目录的 `SOURCE.txt` 中记录 CSV 版本。

## 许可证

点词应用源码采用 [MIT 许可证](LICENSE)。词典数据库及词书取自 ECDICT，随仓库保留 [ECDICT 许可](app/src/main/assets/ECDICT-LICENSE.txt)。复习算法依赖 Java FSRS，随应用提供 [FSRS 许可](app/src/main/assets/FSRS-LICENSE.txt)。随包真人发音的作者、来源链接和各自许可见 [录音目录](app/src/main/assets/recordings/catalog.json)。
