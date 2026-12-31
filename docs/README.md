# OneSwap 功能文档

OneSwap 是一个 Fabric 客户端模组，围绕攻击时武器切换、长矛突进与鞘翅移动提供快捷操作。本文档按功能说明行为、配置和代码入口；版本与默认值以项目源码为准。

## 功能导航

- [PvP 技巧与适用范围](pvp-techniques.md)记录调研来源、适用版本和失败边界。
- [战斗提示](combat-hud.md)说明重锤时机、投掷与落地瞄点、攻击意图识别、主次瞄点、出手虚线、战斗威胁感知、中键锁定与辅助瞄准。
- [双圈预警与威胁动效](combat-threat-arcs.md)记录来源头像、内弧准备进度、苦力怕引信、出手关联、实弹风险与离线关键帧。
- [战斗标注框状态机](combat-marker-state-machine.md)记录框内符号、威胁记忆、生物蓄力和单次攻击伤害下界的验收结果。
- [多目标战斗 HUD 开发计划](combat-hud-plan.md)记录红名规则、穿墙显示边界、多目标预测、代码重构与验证结果。
- [战斗预测与界面升级计划](combat-prediction-plan.md)记录运动预测、标记过滤、纵深选敌、投掷物预览、智能副手和辅助收翼的实施与验证结果。
- [战斗模式与时序](combat-modes.md)说明普通模式、作弊模式和原版交互边界。
- [实施计划](combat-expansion-plan.md)和[开发记录](combat-implementation.md)记录早期战斗扩展。

- [重锤与长矛秒切](combat-swap.md)：攻击分派、武器选择、触发名单和回切。
- [鞘翅烟花助推与护航](fireworks.md)：右键滑翔护航、F 键一键起飞及副手恢复。
- [鞘翅切换与风弹投掷](elytra-wind-charge.md)：胸甲槽交换、风弹起跳与水桶、风弹、细雪桶落地救援。
- [末影珍珠投掷与珍珠风弹](pearl.md)：手动投掷、竖直和斜角接珠、碰撞和速度补偿。
- [设置与触发名单](configuration.md)：按键、设置页、配置文件及名单语法。
- [背包操作与兼容边界](inventory-compat.md)：图腾补位、槽位协议、光标恢复及 IPN 自动补充兼容。

## 代码分层

| 层 | 职责 | 入口 |
|---|---|---|
| 客户端接入 | 注册按键、采样按键边沿、tick 与断线事件、世界渲染回调、提示行 | `OneSwapClient`、`WorldRendererMixin`、`ClientPlayNetworkHandlerMixin`、`Overlay` |
| 输入/攻击编排 | 决定当前输入交给原版还是切换逻辑，换算八向突进方向 | `ThrowController`、`OffhandCoordinator`、`AimAssist`、`SwapController`、`MeleePlan`、`ShieldSlam`、`LungeDirection`、`JumpInjection`、各 mixin |
| 功能策略 | 搜索武器、评估重锤候选、判断威胁、执行装备和烟花流程 | `WeaponScanner`、`MaceEvaluator`、`DamageLedger`、`AttackSignals`、`ThreatAwareness`、`ThreatSource`、`ThreatTracker`、`ElytraSwapper`、`GlideFirework`、`TakeoffSequence`、`LandingAssist`、`LandingPhysics`、`MaceReach`、`MaceWindow`、`DiveForecast`、`AirLanding`、`PlayerPath`、`TotemRefill`、`PearlCatch`、`PearlAim`、`PearlBallistics`、`ArrowAim`、`ArrowBallistics`、`RangedShot`、`MotionFilter`、`TargetTrack`、`AimModel`、`AimSolution`、`AimField`、`AimGuide`、`TargetScan`、`HudView`、`RangedIntent`、`AimFocus`、`AttackMemory`、`TargetLock`、`SecondaryAim`、`CombatScene`、`HudBudget`、`Targeting`、`EnemyMarks`、`ProjectilePath`、`ProjectileForecast`、`IncomingAim`、`MobShot`、`CreeperFuse`、`ShotHistory`、`MarkerPolicy`、`CombatVitals` |
| 状态与协议 | 同步快捷栏、执行背包槽操作、判定槽位、延迟回切 | `SlotSwitcher`、`OffhandState`、`InventorySwapper`、`SlotLookup`、`ReturnScheduler`、`CursorGuard`、`HotbarUse`、`CombatInteraction`、`PearlTracker` |
| 配置与界面 | JSON 配置、设置页、触发名单编辑、HUD 与世界标记 | `OneSwapConfig`、`OneSwapConfigScreen`、`FilterScreen`、`HudLayout`、`CombatFrame`、`CombatHud`、`ThreatArcs`、`ThreatHeads`、`ThreatMotion`、`TargetFrames`、`ForecastHud`、`WorldOverlay`、`WorldMarkers`、`WorldLines`、`AimMotion`、`AimStyle`、`OneEuroFilter`、`HeatTextures`、`AimProjection` |

OneSwap 只在客户端运行。秒切会利用原版客户端交互和服务端包顺序；背包物品交换通过原版槽位操作发给服务端。普通模式默认启用。作弊模式中的临时朝向仅在单次交互内生效，交互结束即恢复。

## 运行版本

当前工程配置面向 Minecraft 1.21.11、Fabric Loader 0.20.1、Fabric API 0.141.6+1.21.11，Yarn 1.21.11+build.6，Java 21。具体依赖约束见 `gradle.properties` 与 `fabric.mod.json`。
