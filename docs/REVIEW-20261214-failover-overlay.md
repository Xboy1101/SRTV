# 播放器自动切换后错误遮罩残留修复

## 用户现象

视频画面已经开始正常播放，但画面中央仍显示：

> 线路和候选站点都无法播放，请返回详情页点「换源」

## 定位结论

该提示只由 `PlayFragment.showFailoverExhausted()` 设置。新视频进入播放状态后，`VodController` 调用 `PlayFragment.onFirstFrame()`（实际回调来自 `VideoView.STATE_PLAYING`），但旧实现只记录播放成功、移除起播看门狗并启动稳定播放/黑屏检查，没有调用 `hideTip()`。因此，如果旧失败提示在新会话成功启动后显示，或者在起播成功前后发生回调交错，错误遮罩会继续覆盖正常视频画面。

此外，候选站点详情请求此前调用 `getDetail(sourceKey, id)`，使用默认 `detailSerial=0`，播放页没有对请求代际做校验；`MSG_SITE_TIMEOUT` 也没有携带它对应的候选请求标识。上一个候选的迟到详情结果或 timeout 有机会推进当前候选状态机，出现“旧请求将新播放判失败”的竞态。

## 修复内容

1. **播放成功立即清理遮罩**：`onFirstFrame()` 在确认播放器进入 `STATE_PLAYING` 后调用 `hideTip()`，隐藏加载文字、加载动画和错误图标。
2. **成功起播终止旧候选自动失败链**：清除当前候选详情 timeout，并使在途候选请求代际失效；剩余候选保留，用户仍可手动换源。
3. **候选详情请求增加代际号**：调用 `SourceViewModel.getDetail(sourceKey, id, serial)`，只接受与 `activeFailoverSerial` 一致的响应。
4. **候选 timeout 绑定代际号**：`MSG_SITE_TIMEOUT` 通过 `Message.arg1` 携带对应请求序号，旧 timeout 不会误处理新候选。
5. **换集/重播/新播放时清理旧候选请求**：避免上一次播放的迟到失败覆盖当前播放状态。
6. **失败提示最终保护**：显示“全部候选失败”前再次检查是否已经进入播放态；若已开始播放则只清理提示，不显示失败文案。
7. **提示 View 生命周期保护**：`setTip()` / `hideTip()` 在主线程更新前重新检查 Fragment 和 View，避免销毁视图后的异步 UI 更新。

## 关键文件

- `app/src/main/java/com/github/tvbox/osc/ui/fragment/PlayFragment.java`
- `app/src/main/java/com/github/tvbox/osc/viewmodel/SourceViewModel.java`（原有 `detailSerial` 支持被复用，本次未修改其实现）
- `app/src/main/java/com/github/tvbox/osc/player/controller/VodController.java`（原有 `STATE_PLAYING -> playStarted()` 回调被复用，本次未修改）

## 本地检查

- 确认 `PlayFragment` 内所有 `onFailoverSiteResult` 调用均携带请求序号。
- 确认候选详情请求使用有 serial 的 `getDetail` 重载。
- 确认 `SourceViewModel` 的成功和失败结果都会回填 `detailSerial`。
- 确认播放成功时清除遮罩并使旧候选请求失效。
- 尝试执行 `./gradlew :app:compileStandardDebugJavaWithJavac --no-daemon`，但 Gradle Wrapper 下载因当前环境无法解析 `mirrors.cloud.tencent.com`（`UnknownHostException`）而失败；本轮未能完成 Android 编译和真机测试。

## 真机回归建议

1. 制造一个首线路起播超时，再让播放器降级后成功出画；错误遮罩应立即消失。
2. 制造首个候选详情请求超时，切换到第二个候选后让第一个候选迟到返回；不得再覆盖第二个候选状态。
3. 候选链进行中手动换集；旧候选 timeout 不得弹出“全部无法播放”。
4. 视频已经播放后，旧候选详情返回；视频继续播放且错误遮罩保持隐藏。
5. 全部候选确实失败且未进入播放态时，仍应显示原失败提示。

## 独立复审后的加固（v2.3.20 合入时）

独立代码复审发现并已修复以下问题：

1. **编译错误**：`LOG.w(...)` 不存在（LOG 工具只有 e/i），改为 `LOG.i(...)`。
2. **真实故障被误判为在播**：原 `isCurrentPlaybackActive()` 的 2.5 秒进度兜底在
   `STATE_ERROR/IDLE/PREPARING/COMPLETED/START_ABORT` 下未清空历史位置证据，
   首帧后短时间内报错会被 `autoRetry()` 当成「仍在播放」吞掉，自动恢复链中断。
   现在这些状态直接清空证据并返回 false；位置兜底只在非错误状态且位置确实前进时生效。
3. **失败遮罩最终保护**：`showFailoverExhausted()` 增加 `firstFrameRecorded`/活动播放早退，
   UI 队列内再检查一次，避免已出画后遮罩残留。
4. **手动换源期间**：起播看门狗遇到 `activeFailoverManual` 只重排不换线，避免清掉用户手动候选请求；
   手动候选全部失败时按当前画面是否还在播区分提示文案。
5. **其余**：看门狗判断顺序恢复为 `firstFrameRecorded` 优先；黑屏检测的 manual 重排移到
   暂停/隐藏判断之后；候选 sourceKey 不一致按失败继续下一个候选（不再白等 12 秒超时）；
   提前返回前清理候选代际号；提示增加 `tipSerial` 防止后到的 `setTip` 反超 `hideTip`；
   `setTip/hideTip` 改用一次 `getActivity()` 判空；`playbackSessionSerial` 加 volatile。

复审后 `compileUniversalGenericNormalReleaseJavaWithJavac` 与
`testUniversalGenericNormalDebugUnitTest` 均通过。
