# rbmk-sim 1.0.3 验收说明（给 Faggy）

## 版本信息
- 版本：rbmk-sim 1.0.3（已入 git；zip 到手包以 SHA-256 为准）
- 打包时间：2026-12-23 (20:35 +08:00)
- **包内源码清单 SHA-256：`aca106dd13a71e1cb5fcf7a3105b76a2c30f592ec9f3c9f9b68785b4faa57fad`**
  （清单 = 除本说明外 11 个文件的路径+内容哈希链，校验命令见下；
  zip 整包哈希在群消息里随包发布。第三版重打：run.sh 回落链二次修复——
  固定 toolchain 目录不存在时不设假 JAVA_HOME，直接放行 PATH javac；
  前两版 `d0aa2902…`、`7fd1493d…` 作废，勿混用）
- 内容：纯源码，9 个 java + stubs/BlockPos + README.md + run.sh + 本说明
- 1.0.3 变更：新增 `runaway` 场景（唯一真正踩到 `>0.3` 门的场景），
  README 补窗口表与反向对照，`scramvoid` 的验收描述订正（见下）。

## 先做完整性校验，过了再跑
1. sha256sum rbmk-sim-1.0.3.zip —— 与群消息里贴的整包哈希一致才算到手包完整
2. 解压后核对源码清单（与上面嵌在账本里的哈希对得上，防止账本被换包）：
   ```bash
   # 解压目录下执行；输出应为 aca106dd13a71e1cb5fcf7a3105b76a2c30f592ec9f3c9f9b68785b4faa57fad
   { find src stubs README.md run.sh -type f | sort | while read -r f; do
       sha256sum "$f" | cut -d' ' -f1
     done; } | sha256sum | cut -d' ' -f1
   ```
   （清单 = 各文件 SHA-256 按路径排序后逐行拼接再取 SHA-256）
3. 解压后核对：src/com/hbmzz/rbmk 下 9 个 .java、stubs、README.md、run.sh、ACCEPTANCE.md

## 运行
    bash run.sh steady | rodworth | pomber | scram | scramvoid | runaway
JDK 8 语法；run.sh 忽略坏的 ambient JAVA_HOME：可信 JAVA_HOME → 本机固定 toolchain
（仅在其真实存在时才采用，不设假路径）→ PATH 上的 javac。Debian 上没有 D: 盘
固定目录时 JAVA_HOME 不被写脏，command -v javac 兜底接管。

## 量化验收判据（六场景全过才算通过）
1. steady：60 s 内频率收敛钉在 50.00 Hz（±0.01），堆功率收敛 ~1601 MW，无持续振铃。
2. rodworth：提棒正反馈推进到沸腾裕量告警；全程无 NaN、无越界值。
3. pomber：泵跳闸 → 温度飞升 → RbmkTiming.tripped() 跳堆落棒 → 功率回落到衰变热水平。
   燃料峰温触发跳堆是设计行为，不是 bug。
   1.0.1 变更：跳堆后观察窗从 20 s 加长到 120 s。实测 P 于 TRIP 后 t≈180 s 收敛到衰变热 228 MW。
   判据更新：TRIP 后 120 s 内 P 单调下降、末值 ≤ 250 MW 即达标（不要求窗口内精确到 228）。
4. scram 双段都看：
   - 耦合段：P 2867→228 MW 过程中 load 列逐行 ≈ 0.85×P，频率全程 50.00 Hz，SHED 标记保留；
   - 固定段：SCRAM 后 ~2.3 s UFLS 触发，shed 列变 SHED，load 闭锁 ~1323 MW 不动，
     最低频率 ~46.35 Hz，120 s 内不自动释放。
5. 任一场景出现 NaN / 越界 / 表格列错位即判失败。
6. scramvoid（1.0.2 新增）：泵全停建满槽空泡（void=0.3）后急停，
   - 内核自检：跳堆分支功率回升会直接抛 IllegalStateException（GUARD VIOLATION）；
   - 场景自检：跳堆后 120 s 内 P 单调下降、末值 ≤ 250 MW，违反打印 RESULT: FAIL 并 exit 1；
   - 正常应见：pre-scram void≥0.15，post-scram P→228 MW，RESULT: PASS。
   **1.0.3 订正**：1.0.2 说这条「专门覆盖 >0.3 功率守卫」是错的。`scram()` 把棒位
   置 0，场景走衰变热分支，压根绕开运行分支里的那行门 —— 实测删门 + 删断言后
   本场景输出与干净版逐字节相同，门在这条里触发 0 次。它护住的是**运行时断言**
   （往衰变分支泄漏空泡反馈会立刻 GUARD VIOLATION，已验证），不是门。门的覆盖
   移交下一条。
7. **runaway（1.0.3 新增，门碰撞场景 + 反向对照）**：棒位 0.28 稳在 P=0.4000
   （刚过 0.3 门槛），停泵建空泡，全程不插棒不跳堆，始终落在运行分支。
   - 判据：停泵后 120 s 内 `finalP >= 0.55` 才 PASS。干净版实测顶到 1.0000
     （3200 MW，void=0.3000，margin −4.97），RESULT: PASS，EXIT=0。
   - **反向对照（必做）**：在 ReactorCore.step() 里删掉这三行——
     ```java
     if (powerFraction > 0.3) {
         target = Math.max(target, 0.4 + 2.0 * voidFraction);
     }
     ```
     重编译后复跑六个场景：`steady / rodworth / pomber / scram / scramvoid`
     全 EXIT=0，**只有 `runaway` EXIT=1**。这就是验收点：门删了，这个场景
     必须变红，否则它就是骗人的绿灯。删门版会打印 REVERSE CONTROL 一行，
     给出 rod 0.253 从 0.9987 跌到 0.3006、rod 0.28 从 1.0000 跌到 0.3479
     的具体数字，方便对照。
   - 判据裕度：0.55 把实测分离带 [0.3479, 1.0000) 切开，红侧余量 0.20、
     绿侧 0.45，这个带里没有更宽的阈值。
   - 棒位窗口（0.252 以下是盲区、0.253 是悬崖）见 README「场景说明」。

## 已知边界（声明在先，不算缺陷）
- 化容系统是 PLACEHOLDER 简化模型，启动 banner 已标注，未全控。
- 耦合负荷口径下堆内事故不缺电；缺电演示看 scram 固定负荷段。
- 物理是厂级集总模型，非子通道代码，详见 README「边界」。
- `>0.3` 那行门在物理上是空泡正反馈的**放大器**，不是护栏：删掉它堆反而更稳。
  它是 RBMK 正反馈缺陷的简化写法，保留它是为了场景可观测，不代表它让堆更安全。