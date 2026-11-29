package com.yzddmr6.prismspace.device;

import static org.junit.Assert.assertTrue;

import android.content.Context;

import androidx.test.platform.app.InstrumentationRegistry;
import androidx.test.runner.AndroidJUnit4;

import com.yzddmr6.prismspace.prism.compose.space.ChannelSource;
import com.yzddmr6.prismspace.prism.compose.space.CreateSpaceResult;
import com.yzddmr6.prismspace.prism.compose.space.DeleteSpaceResult;
import com.yzddmr6.prismspace.prism.compose.space.PrivilegedExecutor;
import com.yzddmr6.prismspace.prism.compose.space.PrivilegedExecutorProvider;
import com.yzddmr6.prismspace.prism.compose.space.PrivilegedResolution;
import com.yzddmr6.prismspace.prism.compose.space.PrivilegedTransport;
import com.yzddmr6.prismspace.prism.compose.space.SpaceDeletionCoordinator;
import com.yzddmr6.prismspace.prism.compose.space.SpaceProvisioningEngine;

import org.junit.Test;
import org.junit.runner.RunWith;

import java.util.concurrent.CountDownLatch;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicReference;

import kotlin.coroutines.Continuation;
import kotlin.coroutines.CoroutineContext;
import kotlin.coroutines.EmptyCoroutineContext;
import kotlin.coroutines.intrinsics.IntrinsicsKt;

/**
 * Destructive drivers selected only by the release-gate host scenario. Host Android-user and DPM
 * facts remain authoritative because deleting a user or installing the target package may kill
 * this process before AndroidJUnit can report its result.
 */
@RunWith(AndroidJUnit4.class)
public final class ProfileLifecycleDriverTest {
    @Test
    public void deleteCurrentProfileThroughProductionPath() {
        Context context = InstrumentationRegistry.getInstrumentation().getTargetContext();
        DeleteSpaceResult result = SpaceDeletionCoordinator.deleteCurrentProfile(context);
        assertTrue("Profile self-deletion returned " + result, result == DeleteSpaceResult.Success.INSTANCE);
    }

    @Test
    public void createProfileThroughProductionPath() throws Exception {
        Context context = InstrumentationRegistry.getInstrumentation().getTargetContext();
        // Same path as the setup wizard's 「用 Root 创建」 button: resolve su through the executor, then create.
        PrivilegedResolution resolution = resolveOffMainThread(
                PrivilegedExecutorProvider.INSTANCE.get(context), new ChannelSource.Button(PrivilegedTransport.SU));
        assertTrue("Root channel resolution returned " + resolution, resolution instanceof PrivilegedResolution.Ready);
        CreateSpaceResult result = SpaceProvisioningEngine.createSpaceBlocking(
                context, ((PrivilegedResolution.Ready) resolution).getShell());
        assertTrue("Root profile creation returned " + result, result instanceof CreateSpaceResult.Success);
    }

    /** Awaits the suspend resolve from this (instrumentation, non-main) thread. */
    private static PrivilegedResolution resolveOffMainThread(PrivilegedExecutor executor, ChannelSource source)
            throws Exception {
        CountDownLatch done = new CountDownLatch(1);
        AtomicReference<Object> outcome = new AtomicReference<>();
        Object immediate = executor.resolve(source, new Continuation<PrivilegedResolution>() {
            @Override public CoroutineContext getContext() { return EmptyCoroutineContext.INSTANCE; }
            @Override public void resumeWith(Object result) { outcome.set(result); done.countDown(); }
        });
        if (immediate != IntrinsicsKt.getCOROUTINE_SUSPENDED()) return (PrivilegedResolution) immediate;
        assertTrue("privileged resolve timed out", done.await(60, TimeUnit.SECONDS));
        Object value = outcome.get();
        if (!(value instanceof PrivilegedResolution)) throw new AssertionError("privileged resolve failed: " + value);
        return (PrivilegedResolution) value;
    }
}
