# SleepTone ProGuard 规则
#
# release 版目前没有开启代码压缩（isMinifyEnabled = false），
# 所以这个文件是空的、只是占位。
#
# 将来如果开启 R8，下面几条大概率要加上：
#
# -keep class org.sleeptone.core.** { *; }   # 核心算法库，字段名会被反射以外的地方用到
# -dontwarn kotlin.**
#
# 开启压缩之后必须重新跑一遍评测：R8 会改变代码布局，
# 有可能让「流式结果 == 离线结果」这条硬门禁失效。
