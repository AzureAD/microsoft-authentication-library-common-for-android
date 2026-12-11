// Copyright (c) Microsoft Corporation. All rights reserved.
// Licensed under the MIT License.
package com.microsoft.identity.common.internal.broker

import android.content.*
import android.content.pm.PackageManager
import android.content.pm.ResolveInfo
import android.os.*
import com.microsoft.identity.common.exception.BrokerCommunicationException
import com.microsoft.identity.common.internal.broker.ipc.BrokerOperationBundle
import org.junit.Assert.*
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.mockito.kotlin.*
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import java.util.concurrent.TimeoutException

/** Covers the actual bind/operation/unbind lifecycle without threads or Binder IPC. */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [Build.VERSION_CODES.P])
class BoundServiceClientLifecycleTest {
    private val context = mock<Context>()
    private val packages = mock<PackageManager>()
    private val binder = mock<IBinder>()
    private val remote = mock<IInterface>()
    private val response = Bundle().apply { putString("response", "synthetic") }
    private val input = BrokerOperationBundle(BrokerOperationBundle.Operation.MSAL_HELLO, "synthetic.broker", Bundle())
    private val client = object : BoundServiceClient<IInterface>(context, "synthetic.Service", "synthetic.BIND", 0) {
        override fun getInterfaceFromIBinder(value: IBinder): IInterface {
            assertSame(binder, value)
            return remote
        }

        override fun performOperationInternal(bundle: BrokerOperationBundle, aidlInterface: IInterface): Bundle {
            assertSame(input, bundle)
            assertSame(remote, aidlInterface)
            return response
        }
    }

    @Before
    fun setUp() {
        whenever(context.packageManager).thenReturn(packages)
        whenever(packages.queryIntentServices(any(), eq(0))).thenReturn(listOf(ResolveInfo()))
        whenever(context.bindService(any(), any(), eq(Context.BIND_AUTO_CREATE))).thenAnswer {
            it.getArgument<ServiceConnection>(1).onServiceConnected(
                ComponentName("synthetic.broker", "synthetic.Service"), binder)
            true
        }
    }

    @Test
    fun supportedServiceUsesExplicitPackageAndComponentAndReturnsOperationResult() {
        assertSame(response, client.performOperation(input))
        val intent = argumentCaptor<Intent>()
        verify(context).bindService(intent.capture(), any(), eq(Context.BIND_AUTO_CREATE))
        assertEquals("synthetic.BIND", intent.firstValue.action)
        assertEquals("synthetic.broker", intent.firstValue.`package`)
        assertEquals(ComponentName("synthetic.broker", "synthetic.Service"), intent.firstValue.component)
        client.disconnect()
        client.disconnect()
        verify(context, times(1)).unbindService(any())
    }

    @Test
    fun absentServiceRejectsOperationWithoutAttemptingBind() {
        whenever(packages.queryIntentServices(any(), eq(0))).thenReturn(emptyList())
        assertThrows(BrokerCommunicationException::class.java) { client.performOperation(input) }
        verify(context, never()).bindService(any(), any(), any<Int>())
        client.disconnect()
        verify(context, never()).unbindService(any())
    }

    @Test
    fun nullServiceQueryIsTreatedAsUnsupported() {
        doReturn(null).whenever(packages).queryIntentServices(any(), eq(0))
        assertFalse(client.isBoundServiceSupported("synthetic.broker"))
    }

    @Test
    fun refusedBindingDoesNotUnbindAnUnregisteredConnection() {
        whenever(context.bindService(any(), any(), any<Int>())).thenReturn(false)
        assertThrows(BrokerCommunicationException::class.java) { client.performOperation(input) }
        client.disconnect()
        verify(context, never()).unbindService(any())
    }

    @Test
    fun bindTimeoutRemainsVisibleAndConnectionCanBeCleanedUp() {
        whenever(context.bindService(any(), any(), any<Int>())).thenReturn(true)
        assertThrows(TimeoutException::class.java) { client.performOperation(input) }
        client.disconnect()
        verify(context).unbindService(any())
    }

    @Test
    fun alreadyUnregisteredServiceDoesNotPreventIdempotentCleanup() {
        client.performOperation(input)
        doThrow(IllegalArgumentException("synthetic framework cleanup race"))
            .whenever(context).unbindService(any())
        client.disconnect()
        client.disconnect()
        verify(context, times(1)).unbindService(any())
    }

    @Test
    fun bindingSecurityFailureIsNotConvertedToSuccessfulResponse() {
        val failure = SecurityException("synthetic permission denial")
        whenever(context.bindService(any(), any(), any<Int>())).thenThrow(failure)
        assertSame(failure, assertThrows(SecurityException::class.java) { client.performOperation(input) })
    }
}
