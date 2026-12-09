// Copyright (c) Microsoft Corporation. All rights reserved.
// Licensed under the MIT License.

package com.microsoft.identity.common.java.opentelemetry

import io.opentelemetry.api.baggage.Baggage
import io.opentelemetry.api.trace.Span
import io.opentelemetry.api.trace.SpanContext
import io.opentelemetry.api.trace.TraceFlags
import io.opentelemetry.api.trace.TraceState
import io.opentelemetry.context.Context
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertSame
import org.junit.Test

/** Verifies the context carrier contract against the OpenTelemetry propagators we ship. */
class TextMapPropagatorExtensionTest {
    @Test
    fun injectAndExtract_preservesTraceStateSamplingAndBaggage() {
        val spanContext = SpanContext.create(
            "0123456789abcdef0123456789abcdef",
            "0123456789abcdef",
            TraceFlags.getSampled(),
            TraceState.builder().put("vendor", "value").build()
        )
        val context = Baggage.builder().put("test-key", "test-value").build()
            .storeInContext(Context.root().with(Span.wrap(spanContext)))

        val carrier = TextMapPropagatorExtension.inject(context)
        val extracted = requireNotNull(TextMapPropagatorExtension.extract(carrier))

        val restored = Span.fromContext(extracted).spanContext
        assertEquals(spanContext.traceId, restored.traceId)
        assertEquals(spanContext.spanId, restored.spanId)
        assertEquals(spanContext.traceFlags, restored.traceFlags)
        assertEquals(spanContext.traceState, restored.traceState)
        assertEquals("test-value", Baggage.fromContext(extracted).getEntryValue("test-key"))
    }

    @Test
    fun extract_invalidTraceParent_doesNotCreateAValidSpan() {
        Context.root().makeCurrent().use {
            val extracted = requireNotNull(
                TextMapPropagatorExtension.extract(
                    mapOf("traceparent" to "invalid", "tracestate" to "vendor=value")
                )
            )

            assertFalse(Span.fromContext(extracted).spanContext.isValid)
        }
    }

    @Test
    fun extract_emptyCarrier_preservesAmbientContext() {
        val context = Context.root().with(
            Span.wrap(
                SpanContext.create(
                    "0123456789abcdef0123456789abcdef",
                    "0123456789abcdef",
                    TraceFlags.getDefault(),
                    TraceState.getDefault()
                )
            )
        )

        context.makeCurrent().use {
            assertSame(context, TextMapPropagatorExtension.extract(emptyMap()))
        }
    }
}
