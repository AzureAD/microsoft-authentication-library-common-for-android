// Copyright (c) Microsoft Corporation. All rights reserved.
// Licensed under the MIT License.
package com.microsoft.identity.common.java.controllers

import com.microsoft.identity.common.java.AuthenticationConstants
import com.microsoft.identity.common.java.commands.*
import com.microsoft.identity.common.java.commands.parameters.CommandParameters
import com.microsoft.identity.common.java.exception.BaseException
import com.microsoft.identity.common.java.exception.ClientException
import com.microsoft.identity.common.java.exception.UserCancelException
import com.microsoft.identity.common.java.interfaces.IPlatformComponents
import com.microsoft.identity.common.java.logging.DiagnosticContext
import com.microsoft.identity.common.java.net.CancellationSignal
import com.microsoft.identity.common.java.providers.oauth2.AuthorizationResult
import com.microsoft.identity.common.java.request.SdkType
import com.microsoft.identity.common.java.result.AcquireTokenResult
import com.microsoft.identity.common.java.result.LocalAuthenticationResult
import com.microsoft.identity.common.java.result.VoidResult
import com.microsoft.identity.common.java.util.IPlatformUtil
import com.microsoft.identity.common.java.util.ported.LocalBroadcaster
import com.microsoft.identity.common.java.util.ported.PropertyBag
import org.junit.After
import org.junit.Assert.*
import org.junit.Before
import org.junit.Test
import org.mockito.kotlin.*
import java.io.IOException
import java.util.UUID
import java.util.concurrent.CountDownLatch
import java.util.concurrent.ExecutionException
import java.util.concurrent.RejectedExecutionException
import java.util.concurrent.TimeUnit

/** Exercises public dispatch paths, including callbacks, coalescing and executor lifecycle. */
class CommandDispatcherExecutionContractTest {
    private val components = mock<IPlatformComponents>()
    private val platform = mock<IPlatformUtil>()
    private val callback = mock<CommandCallback<Any?, BaseException>>()
    private val posted = CountDownLatch(1)

    @Before
    fun setUp() {
        CommandDispatcher.clearState()
        CommandDispatcher.clearCommandCache()
        whenever(components.platformUtil).thenReturn(platform)
        doAnswer {
            try {
                it.getArgument<Runnable>(0).run()
            } finally {
                posted.countDown()
            }
            null
        }.whenever(platform).postCommandResult(any())
    }

    @After
    fun tearDown() {
        CommandDispatcher.clearState()
        CommandDispatcher.clearCommandCache()
        DiagnosticContext.INSTANCE.clear()
    }

    @Test
    fun silentResultPreservesValueCorrelationAndDispatchesOneCallback() {
        val command = command()
        whenever(command.execute()).thenReturn("synthetic-result")
        val result = CommandDispatcher.submitSilentReturningFuture(command).get(5, TimeUnit.SECONDS)
        assertEquals(ICommandResult.ResultStatus.COMPLETED, result.status)
        assertEquals("synthetic-result", result.result)
        assertEquals(command.parameters.correlationId, result.correlationId)
        awaitCallback()
        verify(callback).onTaskCompleted("synthetic-result")
        verify(callback, never()).onCancel()
        verify(platform).onReturnCommandResult(command)
    }

    @Test
    fun silentNullResultIsACompletedCallbackRatherThanAnError() {
        val result = CommandDispatcher.submitSilentReturningFuture(command()).get(5, TimeUnit.SECONDS)
        assertEquals(ICommandResult.ResultStatus.COMPLETED, result.status)
        assertNull(result.result)
        awaitCallback()
        verify(callback).onTaskCompleted(null)
    }

    @Test
    fun voidCommandCompletesWithoutInvokingTokenSuccessCallback() {
        val command = command()
        val value = mock<VoidResult>()
        whenever(command.execute()).thenReturn(value)
        val result = CommandDispatcher.submitSilentReturningFuture(command).get(5, TimeUnit.SECONDS)
        assertEquals(ICommandResult.ResultStatus.VOID, result.status)
        assertSame(value, result.result)
        awaitCallback()
        verifyNoInteractions(callback)
    }

    @Test
    fun domainFailurePreservesExceptionAndRoutesToErrorCallback() {
        val command = command()
        val error = ClientException("synthetic_error", "synthetic failure")
        whenever(command.execute()).thenThrow(error)
        val result = CommandDispatcher.submitSilentReturningFuture(command).get(5, TimeUnit.SECONDS)
        assertEquals(ICommandResult.ResultStatus.ERROR, result.status)
        assertSame(error, result.result)
        awaitCallback()
        verify(callback).onError(same(error))
        verify(callback, never()).onTaskCompleted(anyOrNull())
    }

    @Test
    fun unexpectedCheckedFailureIsConvertedBeforeErrorCallback() {
        val command = command()
        val error = IOException("synthetic transport failure")
        whenever(command.execute()).thenThrow(error)
        val result = CommandDispatcher.submitSilentReturningFuture(command).get(5, TimeUnit.SECONDS)
        assertEquals(ICommandResult.ResultStatus.ERROR, result.status)
        assertTrue(result.result is BaseException)
        assertSame(error, (result.result as BaseException).cause)
        awaitCallback()
        verify(callback).onError(same(result.result as BaseException))
    }

    @Test
    fun userCancellationHasNoErrorOrSuccessCallback() {
        val command = command()
        whenever(command.execute()).thenThrow(UserCancelException())
        val result = CommandDispatcher.submitSilentReturningFuture(command).get(5, TimeUnit.SECONDS)
        assertEquals(ICommandResult.ResultStatus.CANCEL, result.status)
        assertNull(result.result)
        awaitCallback()
        verify(callback).onCancel()
        verify(callback, never()).onError(any())
        verify(callback, never()).onTaskCompleted(anyOrNull())
    }

    @Test
    fun successfulTokenCommandUnwrapsLocalResultAndAttachesCorrelation() {
        val command = command()
        val local = mock<LocalAuthenticationResult>()
        val tokenResult = AcquireTokenResult().apply { localAuthenticationResult = local }
        whenever(command.execute()).thenReturn(tokenResult)
        val result = CommandDispatcher.submitSilentReturningFuture(command).get(5, TimeUnit.SECONDS)
        assertEquals(ICommandResult.ResultStatus.COMPLETED, result.status)
        assertSame(local, result.result)
        verify(local).setCorrelationId(command.parameters.correlationId)
        awaitCallback()
        verify(callback).onTaskCompleted(same(local))
    }

    @Test
    fun fatalWorkerFailureCompletesFutureExceptionallyAndNotifiesCaller() {
        val command = command()
        val failure = AssertionError("synthetic provider failure")
        whenever(command.execute()).thenThrow(failure)
        val future = CommandDispatcher.submitSilentReturningFuture(command)
        val error = assertThrows(ExecutionException::class.java) { future.get(5, TimeUnit.SECONDS) }
        assertTrue(error.cause is ExecutionException)
        assertSame(failure, error.cause!!.cause)
        awaitCallback()
        verify(callback).onError(any())
    }

    @Test
    fun cacheEligibleDuplicateSharesExecutionAndBothCallersReceiveResult() {
        val command = command()
        val entered = CountDownLatch(1)
        val release = CountDownLatch(1)
        val callbacks = CountDownLatch(2)
        doAnswer { callbacks.countDown(); null }.whenever(callback).onTaskCompleted("shared-result")
        whenever(command.isEligibleForCaching).thenReturn(true)
        whenever(command.execute()).thenAnswer {
            entered.countDown()
            check(release.await(5, TimeUnit.SECONDS))
            "shared-result"
        }
        val first = CommandDispatcher.submitSilentReturningFuture(command)
        try {
            assertTrue(entered.await(5, TimeUnit.SECONDS))
            assertTrue(CommandDispatcher.isCommandOutstanding(command))
            assertEquals(1, CommandDispatcher.outstandingCommands())
            val second = CommandDispatcher.submitSilentReturningFuture(command)
            assertSame(first, second)
        } finally {
            release.countDown()
        }
        assertEquals("shared-result", first.get(5, TimeUnit.SECONDS).result)
        assertTrue("Both coalesced callbacks must complete", callbacks.await(5, TimeUnit.SECONDS))
        verify(command, times(1)).execute()
    }

    @Test
    fun nonCacheableIdenticalCommandExecutesSeparatelyForEachSubmission() {
        val command = command()
        whenever(command.execute()).thenReturn("uncached")
        val first = CommandDispatcher.submitSilentReturningFuture(command)
        val second = CommandDispatcher.submitSilentReturningFuture(command)
        assertNotSame(first, second)
        assertEquals("uncached", first.get(5, TimeUnit.SECONDS).result)
        assertEquals("uncached", second.get(5, TimeUnit.SECONDS).result)
        verify(command, times(2)).execute()
    }

    @Test
    fun workerReceivesOwnedCancellationSignal() {
        val command = command()
        whenever(command.execute()).thenAnswer { CancellationSignal.getCurrentThreadSignal() }
        val future = CommandDispatcher.submitSilentReturningFuture(command)
        assertSame(future.cancellationSignal, future.get(5, TimeUnit.SECONDS).result)
        assertNull(CancellationSignal.getCurrentThreadSignal())
    }

    @Test
    fun fireAndForgetFutureStillReturnsResultAndPostsCallback() {
        val command = command()
        whenever(command.execute()).thenReturn("background-result")
        val result = CommandDispatcher.submitAndForgetReturningFuture(command).get(5, TimeUnit.SECONDS)
        assertEquals("background-result", result.result)
        awaitCallback()
        verify(callback).onTaskCompleted("background-result")
    }

    @Test
    fun fireAndForgetEntryPointDispatchesDomainFailure() {
        val command = command()
        val error = ClientException("synthetic_error", "synthetic background failure")
        whenever(command.execute()).thenThrow(error)
        CommandDispatcher.submitAndForget(command)
        awaitCallback()
        verify(callback).onError(same(error))
    }

    @Test
    fun fireAndForgetFatalFailurePropagatesThroughFuture() {
        val command = command()
        whenever(command.execute()).thenThrow(AssertionError("synthetic fatal error"))
        val future = CommandDispatcher.submitAndForgetReturningFuture(command)
        assertThrows(ExecutionException::class.java) { future.get(5, TimeUnit.SECONDS) }
        awaitCallback()
        verify(callback).onError(any())
    }

    @Test
    fun silentEntryPointPostsCompletionWithoutExposingFuture() {
        val command = command()
        whenever(command.execute()).thenReturn("silent-entry-result")
        CommandDispatcher.submitSilent(command)
        awaitCallback()
        verify(callback).onTaskCompleted("silent-entry-result")
    }

    @Test
    fun dcfAuthorizationSyncReturnsAuthorizationResult() {
        val command = configured(mock<DeviceCodeFlowAuthResultCommand>())
        val result = mock<AuthorizationResult<*, *>>()
        doReturn(result).whenever(command).execute()
        assertSame(result, CommandDispatcher.submitDcfAuthResultSilent(command))
    }

    @Test
    fun dcfAuthorizationSyncPreservesDomainFailure() {
        val command = configured(mock<DeviceCodeFlowAuthResultCommand>())
        val error = ClientException("synthetic_dcf", "synthetic authorization error")
        whenever(command.execute()).thenThrow(error)
        assertSame(error, assertThrows(ClientException::class.java) {
            CommandDispatcher.submitDcfAuthResultSilent(command)
        })
    }

    @Test
    fun dcfAuthorizationSyncReportsCancellationAsUserCancellation() {
        val command = configured(mock<DeviceCodeFlowAuthResultCommand>())
        whenever(command.execute()).thenThrow(UserCancelException())
        assertThrows(UserCancelException::class.java) { CommandDispatcher.submitDcfAuthResultSilent(command) }
    }

    @Test
    fun dcfTokenSyncUnwrapsLocalAuthenticationResult() {
        val command = configured(mock<DeviceCodeFlowTokenResultCommand>())
        val local = mock<LocalAuthenticationResult>()
        doReturn(AcquireTokenResult().apply { localAuthenticationResult = local }).whenever(command).execute()
        assertSame(local, CommandDispatcher.submitDcfTokenResultSilent(command))
    }

    @Test
    fun dcfTokenSyncPreservesDomainFailure() {
        val command = configured(mock<DeviceCodeFlowTokenResultCommand>())
        val error = ClientException("synthetic_dcf", "synthetic token error")
        whenever(command.execute()).thenThrow(error)
        assertSame(error, assertThrows(ClientException::class.java) {
            CommandDispatcher.submitDcfTokenResultSilent(command)
        })
    }

    @Test
    fun dcfTokenSyncReportsCancellationAsUserCancellation() {
        val command = configured(mock<DeviceCodeFlowTokenResultCommand>())
        whenever(command.execute()).thenThrow(UserCancelException())
        assertThrows(UserCancelException::class.java) { CommandDispatcher.submitDcfTokenResultSilent(command) }
    }

    @Test
    fun stopRejectsNewSilentWorkUntilResetThenNewWorkCompletes() {
        CommandDispatcher.stopSilentRequestExecutor()
        assertThrows(RejectedExecutionException::class.java) {
            CommandDispatcher.submitSilentReturningFuture(command())
        }
        CommandDispatcher.resetSilentRequestExecutor()
        val command = command()
        whenever(command.execute()).thenReturn("after-reset")
        assertEquals("after-reset",
            CommandDispatcher.submitSilentReturningFuture(command).get(5, TimeUnit.SECONDS).result)
    }

    @Test
    fun expandedExecutorRejectsNonBrokerWithoutChangingPool() {
        val original = CommandDispatcher.getSilentExecutorPoolSize()
        for (packageName in listOf("", "synthetic.client", "com.azure.authenticator.impostor")) {
            val error = assertThrows(ClientException::class.java) {
                CommandDispatcher.initializeSilentExecutorWithExpandedPool(packageName)
            }
            assertEquals("broker_only_operation", error.errorCode)
            assertEquals(original, CommandDispatcher.getSilentExecutorPoolSize())
        }
    }

    @Test
    fun recognizedBrokerPackagesCanExpandAndResetSilentExecutor() {
        for (packageName in listOf(
            AuthenticationConstants.Broker.AZURE_AUTHENTICATOR_APP_PACKAGE_NAME,
            AuthenticationConstants.Broker.COMPANY_PORTAL_APP_PACKAGE_NAME,
            AuthenticationConstants.Broker.LTW_APP_PACKAGE_NAME
        )) {
            CommandDispatcher.initializeSilentExecutorWithExpandedPool(packageName)
            assertEquals(Runtime.getRuntime().availableProcessors(), CommandDispatcher.getSilentExecutorPoolSize())
            CommandDispatcher.resetSilentRequestExecutor()
            assertEquals(CommandDispatcher.getDefaultSilentExecutorPoolSize(),
                CommandDispatcher.getSilentExecutorPoolSize())
        }
    }

    @Test
    fun resetInterruptsStalledOldWorkerAndAcceptsNewWork() {
        val entered = CountDownLatch(1)
        val interrupted = CountDownLatch(1)
        val release = CountDownLatch(1)
        val command = command()
        whenever(command.execute()).thenAnswer {
            entered.countDown()
            try {
                check(release.await(5, TimeUnit.SECONDS))
                "old-result"
            } catch (error: InterruptedException) {
                interrupted.countDown()
                throw error
            }
        }
        val old = CommandDispatcher.submitSilentReturningFuture(command)
        try {
            assertTrue(entered.await(5, TimeUnit.SECONDS))
            CommandDispatcher.resetSilentRequestExecutor()
            assertTrue(interrupted.await(5, TimeUnit.SECONDS))
            assertEquals(ICommandResult.ResultStatus.ERROR, old.get(5, TimeUnit.SECONDS).status)
            val next = command()
            whenever(next.execute()).thenReturn("replacement-result")
            assertEquals("replacement-result",
                CommandDispatcher.submitSilentReturningFuture(next).get(5, TimeUnit.SECONDS).result)
        } finally {
            release.countDown()
        }
    }

    @Test
    fun interactiveDispatchUnwrapsResultAndUnregistersItsReceiver() {
        val command = configured(mock<InteractiveTokenCommand>())
        val local = mock<LocalAuthenticationResult>()
        whenever(command.execute()).thenReturn(AcquireTokenResult().apply { localAuthenticationResult = local })
        CommandDispatcher.beginInteractive(command)
        awaitCallback()
        verify(callback).onTaskCompleted(same(local))
        assertFalse(LocalBroadcaster.INSTANCE.hasReceivers(
            AuthenticationConstants.LocalBroadcasterAliases.RETURN_AUTHORIZATION_REQUEST_RESULT))
    }

    @Test
    fun interactiveCancellationUsesCancellationCallback() {
        val command = configured(mock<InteractiveTokenCommand>())
        whenever(command.execute()).thenThrow(UserCancelException())
        CommandDispatcher.beginInteractive(command)
        awaitCallback()
        verify(callback).onCancel()
        verify(callback, never()).onError(any())
    }

    @Test
    fun interactiveDomainFailureIsReturnedThroughErrorCallback() {
        val command = configured(mock<InteractiveTokenCommand>())
        val error = ClientException("synthetic_interactive", "synthetic failure")
        whenever(command.execute()).thenThrow(error)
        CommandDispatcher.beginInteractive(command)
        awaitCallback()
        verify(callback).onError(same(error))
    }

    @Test
    fun interactiveCompletionBroadcastForwardsSessionCodesAndPayload() {
        val command = configured(mock<InteractiveTokenCommand>())
        val finished = CountDownLatch(1)
        val bag = PropertyBag().apply {
            put(AuthenticationConstants.LocalBroadcasterFields.REQUEST_CODE, 42)
            put(AuthenticationConstants.LocalBroadcasterFields.RESULT_CODE, 73)
        }
        doAnswer { finished.countDown(); null }.whenever(command)
            .onFinishAuthorizationSession(42, 73, bag)
        whenever(command.execute()).thenAnswer {
            LocalBroadcaster.INSTANCE.broadcast(
                AuthenticationConstants.LocalBroadcasterAliases.RETURN_AUTHORIZATION_REQUEST_RESULT, bag)
            check(finished.await(5, TimeUnit.SECONDS))
            null
        }
        CommandDispatcher.beginInteractive(command)
        awaitCallback()
        verify(command).onFinishAuthorizationSession(42, 73, bag)
        verify(callback).onTaskCompleted(null)
    }

    @Test
    fun receiverFailureOverridesOtherwiseSuccessfulInteractiveCompletion() {
        val command = configured(mock<InteractiveTokenCommand>())
        val failure = IllegalStateException("synthetic completion failure")
        val barrier = "synthetic-barrier-${UUID.randomUUID()}"
        val completed = CountDownLatch(1)
        val bag = PropertyBag()
        LocalBroadcaster.INSTANCE.registerCallback(barrier) { completed.countDown() }
        doThrow(failure).whenever(command).onFinishAuthorizationSession(-1, -1, bag)
        whenever(command.execute()).thenAnswer {
            LocalBroadcaster.INSTANCE.broadcast(
                AuthenticationConstants.LocalBroadcasterAliases.RETURN_AUTHORIZATION_REQUEST_RESULT, bag)
            LocalBroadcaster.INSTANCE.broadcast(barrier, PropertyBag())
            check(completed.await(5, TimeUnit.SECONDS))
            null
        }
        try {
            CommandDispatcher.beginInteractive(command)
            awaitCallback()
            val error = argumentCaptor<BaseException>()
            verify(callback).onError(error.capture())
            assertSame(failure, error.firstValue.cause)
            verify(callback, never()).onTaskCompleted(anyOrNull())
        } finally {
            LocalBroadcaster.INSTANCE.unregisterCallback(barrier)
        }
    }

    private fun command(): BaseCommand<Any?> = configured(mock())

    private fun <T : BaseCommand<*>> configured(command: T): T {
        val parameters = CommandParameters.builder().platformComponents(components)
            .correlationId(UUID.randomUUID().toString()).sdkType(SdkType.MSAL)
            .sdkVersion("synthetic").build()
        whenever(command.parameters).thenReturn(parameters)
        whenever(command.callback).thenReturn(callback)
        whenever(command.publicApiId).thenReturn("synthetic-api")
        return command
    }

    private fun awaitCallback() {
        assertTrue("Callback was not posted", posted.await(5, TimeUnit.SECONDS))
    }
}
