# PvP 技巧与适用范围

实现面向 Java 版 1.21.11。社区资料用于筛选操作，具体调用顺序、碰撞、环境属性和物品类型以本地 Yarn 1.21.11+build.6 对应的原版类为准。视频仅采用公开章节信息，不据此推断具体数值。

| 技巧及资料 | 适用条件 | 失败边界及取舍 |
|---|---|---|
| [斜角接珠，1:36](https://www.youtube.com/watch?v=YfRISckNlbg&t=96s)与[重锤技巧章节](https://www.youtube.com/watch?v=568an0Md-gY) | 1.21 系列的珍珠和风弹。先投向敌方上空，再以风弹拦截 | 珍珠有随机散度，两次投掷都继承位移。地形、移动目标、玩家延迟会使预测失效。没有可行交点时不消耗第二件物品 |
| [落地水、风弹、细雪桶](https://minecraft.wiki/w/Tutorial%3ABreaking_a_fall?mobileaction=toggle_view_desktop)与[细雪](https://minecraft.wiki/w/Powder_Snow) | 水桶、1.17 起的细雪桶、1.21 起的风弹。在坠落途中预测可触及的落点 | 水在部分环境会蒸发，部分方块只会含水。细雪桶使用方块交互。风弹需要飞行时间，不能在任意高度提前触发。优先支持明确的上表面，跳过无落点场景 |
| [图腾管理](https://mctrainer.club/guides/totem-management)与[不死图腾](https://minecraft.wiki/w/Totem_of_undying) | Java 版图腾须在手中才会生效。识别本地激活事件，或按键将备份补入空副手 | 副手有物品时不强换。背包同步、无备用图腾和再次致命伤均可能导致补充失败 |
| [重锤与风爆](https://www.minecraft.net/en-us/article/the-rewards-tricky-trials)与[滑翔下砸、破盾](https://moonrisesmp.net/guides/mace-pvp/) | 1.21 起重锤在足够跌距时能砸击。滑翔接近后手动脱翼，下降中判断出手距离 | 原版 1.21.11 的 `MaceItem.shouldDealAdditionalDamage` 要求跌距严格大于 1.5 格且没有滑翔。脱翼提示不替代脱翼键。未命中仍有摔伤风险 |
| [弓箭与弩箭](https://minecraft.wiki/w/Arrow)及[弩的弹种](https://minecraft.wiki/w/Crossbow) | 拉弓或持已装箭的弩，按当前初速、下坠与目标短时运动计算瞄点 | 不为烟花弩套用箭的轨迹。变向、掩体、液体和散度会影响命中，仅作提示 |
