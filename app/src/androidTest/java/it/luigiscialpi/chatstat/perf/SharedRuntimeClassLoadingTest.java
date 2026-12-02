package it.luigiscialpi.chatstat.perf;

import static org.junit.Assert.assertSame;
import static org.junit.Assert.assertTrue;

import android.app.Instrumentation;
import android.content.pm.ApplicationInfo;
import android.util.Log;
import androidx.test.ext.junit.runners.AndroidJUnit4;
import androidx.test.platform.app.InstrumentationRegistry;
import it.luigiscialpi.chatstat.data.db.DatabaseProvider;
import it.luigiscialpi.chatstat.data.db.dao.MessageDao;
import org.junit.Test;
import org.junit.runner.RunWith;

@RunWith(AndroidJUnit4.class)
public class SharedRuntimeClassLoadingTest {
    @Test
    public void loadsSharedAbiFromTarget() throws ClassNotFoundException {
        Instrumentation instrumentation = InstrumentationRegistry.getInstrumentation();
        ClassLoader targetLoader = instrumentation.getTargetContext().getClassLoader();
        for (String name : new String[] {
                "kotlin.jvm.internal.Intrinsics",
                "kotlin.LazyKt",
                "kotlin.Lazy",
                "kotlin.jvm.functions.Function0",
                "androidx.tracing.Trace"
        }) {
            Class<?> sharedClass = Class.forName(name, true, targetLoader);
            assertSame(sharedClass, Class.forName(name, true, getClass().getClassLoader()));
            Log.i("ChatStatClassLoading", name + " loader=" + sharedClass.getClassLoader());
        }
        assertTrue(Class.forName("kotlin.Lazy", true, targetLoader).isInterface());
        assertTrue(Class.forName("kotlin.jvm.functions.Function0", true, targetLoader).isInterface());
        assertTrue(DatabaseProvider.class.isInterface());
        assertSame(MessageDao.class, Class.forName(MessageDao.class.getName(), true, targetLoader));
        ApplicationInfo target = instrumentation.getTargetContext().getApplicationInfo();
        Log.i("ChatStatClassLoading", "target=" + target.packageName
                + " debuggable=" + ((target.flags & ApplicationInfo.FLAG_DEBUGGABLE) != 0)
                + " apk=" + target.sourceDir
                + " dao=" + MessageDao.class.getName());
    }
}
