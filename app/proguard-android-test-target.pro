# Only for -PreleaseAndroidTest=true. AGP removes shared dependencies from the test APK.
# Preserve the shared ABI used by AndroidJUnitRunner and the unchanged perf harness.
-keep class androidx.tracing.Trace { public static *; }
-keep class kotlin.jvm.internal.Intrinsics { public static *; }
-keep class kotlin.jvm.internal.Lambda { *; }
-keep interface kotlin.jvm.internal.FunctionBase { *; }
-keep interface kotlin.Function { *; }
-keep interface kotlin.jvm.functions.Function0 { *; }
-keep interface kotlin.jvm.functions.Function1 { *; }
-keep interface kotlin.Lazy { *; }
-keep class kotlin.LazyKt** {
    public static kotlin.Lazy lazy(kotlin.jvm.functions.Function0);
}
-keep class kotlin.coroutines.** { *; }
-keep class kotlin.Result { *; }
-keep class kotlin.ResultKt { *; }
-keep class kotlinx.coroutines.** { *; }
-keep class kotlinx.coroutines.BuildersKt { public static *; }

# Keep facade owners as well as inherited methods: test bytecode calls the facade.
-keep class kotlin.collections.CollectionsKt** {
    public static java.util.List listOf(java.lang.Object);
    public static java.util.List listOf(java.lang.Object[]);
    public static java.util.List emptyList();
    public static java.util.List mutableListOf(java.lang.Object[]);
    public static java.util.List createListBuilder();
    public static java.util.List build(java.util.List);
    public static int collectionSizeOrDefault(java.lang.Iterable, int);
    public static java.lang.Object first(java.util.List);
    public static java.util.List sortedWith(java.lang.Iterable, java.util.Comparator);
    public static java.util.Set toSet(java.lang.Iterable);
    public static java.lang.String joinToString$default(java.lang.Iterable, java.lang.CharSequence, java.lang.CharSequence, java.lang.CharSequence, int, java.lang.CharSequence, kotlin.jvm.functions.Function1, int, java.lang.Object);
}
-keep class kotlin.collections.SetsKt** {
    public static java.util.Set setOf(java.lang.Object[]);
    public static java.util.Set minus(java.util.Set, java.lang.Object);
}
-keep class kotlin.comparisons.ComparisonsKt** {
    public static int compareValues(java.lang.Comparable, java.lang.Comparable);
}
-keep class kotlin.io.CloseableKt {
    public static void closeFinally(java.io.Closeable, java.lang.Throwable);
}
-keep class kotlin.io.FilesKt** {
    public static java.io.File copyTo$default(...);
    public static void writeText$default(...);
}
-keep class kotlin.text.CharsKt** {
    public static int checkRadix(int);
}
-keep class kotlin.text.StringsKt** {
    public static java.lang.String padStart(java.lang.String, int, char);
    public static java.lang.String replace$default(java.lang.String, java.lang.String, java.lang.String, boolean, int, java.lang.Object);
    public static java.lang.String trimIndent(java.lang.String);
}

-keep class it.luigiscialpi.chatstat.domain.lexical.EmojiExtractor { *; }
-keep class it.luigiscialpi.chatstat.domain.lexical.LexicalRanking { *; }
-keep class it.luigiscialpi.chatstat.domain.activity.** { *; }
-keep class it.luigiscialpi.chatstat.data.db.model.EmojiStat { *; }
-keep class it.luigiscialpi.chatstat.data.db.model.LinkStat { *; }
-keep class it.luigiscialpi.chatstat.data.db.model.MediaStat { *; }
-keep class it.luigiscialpi.chatstat.data.db.model.MediaTypeStat { *; }
-keep class it.luigiscialpi.chatstat.data.db.model.UserEmojiStat { *; }
-keep class it.luigiscialpi.chatstat.data.db.model.WordMessageResult { *; }
-keep class it.luigiscialpi.chatstat.data.db.model.WordSearchResult { *; }
-keep,allowoptimization,allowobfuscation class it.luigiscialpi.chatstat.data.db.ActiveDatabaseProvider {
    public <init>(...);
    public boolean isLiteMode();
    public void setLiteMode(boolean);
}
-keep,allowoptimization,allowobfuscation class it.luigiscialpi.chatstat.data.db.WhatsAppDatabase {
    public <init>(...);
    public void open(...);
    public void close();
    public *** getMsgDb();
}
-keep,allowoptimization,allowobfuscation class it.luigiscialpi.chatstat.data.repository.AnalyticsRepository {
    public <init>(...);
    public *** getQuickGlobalStats(...);
    public *** getSlowGlobalStats(...);
    public *** getQuickChatStats(...);
    public *** getSlowChatStats(...);
    public *** searchWord*(...);
    public *** getWordMessages*(...);
    public *** getWordSuggestions*(...);
    public *** getMediaFiles*(...);
    public *** getLinkStats*(...);
}
-keep,allowoptimization,allowobfuscation class it.luigiscialpi.chatstat.data.cache.CacheManager {
    public <init>(...);
    public *** clearRootCache(...);
}
-keep,allowoptimization,allowobfuscation class it.luigiscialpi.chatstat.data.db.dao.ChatDao { public <init>(...); }
-keep,allowoptimization,allowobfuscation class it.luigiscialpi.chatstat.data.db.dao.ContactDao { public <init>(...); }

# The fake provider lives in the test APK; R8 must not specialize its interface away.
-keep,allowobfuscation interface it.luigiscialpi.chatstat.data.db.DatabaseProvider { *; }
# Keep test entry points (including Kotlin default bridges), but optimize their bodies.
-keep,allowoptimization,allowobfuscation class it.luigiscialpi.chatstat.data.db.dao.MessageDao {
    public <init>(...);
    public int getTotalMessageCount();
    public int getGlobalTextMessageCount();
    public *** get*Distribution*(...);
    public *** getActivityAggregates(...);
    public *** getEmojiStatsBySender(...);
    public *** getMonthlyTrend*(...);
    public *** buildLexicalDeltaStream*(...);
    public *** searchWordFrequency*(...);
    public *** searchWordMessages*(...);
    public *** getMediaFiles*(...);
    public *** getMediaStats*(...);
    public int getMediaCount*(...);
    public *** getLinkStats*(...);
    public *** getLinkStatsBySender*(...);
    public *** getMessageCountBySender*(...);
    public *** getConversationStartersBySender*(...);
    public *** getAverageResponseTime*(...);
    public *** getChatSenderStats*(...);
    public *** getMessageCountForChat*(...);
    public *** getAverageMessageLength*(...);
    public *** getLongestMessage(...);
    public *** getTopStickers*(...);
    public int getChatTextMessageCount(long);
}
-keep class it.luigiscialpi.chatstat.data.db.model.ChatMessageCount { *; }
-keep class it.luigiscialpi.chatstat.data.db.model.LexicalDelta { *; }
-keep class it.luigiscialpi.chatstat.data.db.model.SenderStat { *; }
-keep class it.luigiscialpi.chatstat.data.db.model.StickerStat { *; }
-keep class it.luigiscialpi.chatstat.domain.chatstats.ChatSenderStats { *; }
-keep,allowoptimization,allowobfuscation class it.luigiscialpi.chatstat.data.db.RootIndexes {
    public *** createAll*(...);
}
-keep,allowoptimization,allowobfuscation class it.luigiscialpi.chatstat.data.lite.LiteDatabase {
    public <init>(...);
    public *** getOrCreate(...);
    public void ensureIndexes(...);
    public void close(...);
}
-keep,allowoptimization,allowobfuscation class it.luigiscialpi.chatstat.telemetry.TelemetryPrefsStore { public <init>(...); }
-keep,allowoptimization,allowobfuscation class it.luigiscialpi.chatstat.telemetry.InstallationIdRepository { public <init>(...); }
-keep,allowoptimization,allowobfuscation class it.luigiscialpi.chatstat.telemetry.TelemetryRepository { public <init>(...); }
