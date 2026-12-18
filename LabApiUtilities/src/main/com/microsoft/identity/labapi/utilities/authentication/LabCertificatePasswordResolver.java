// Copyright (c) Microsoft Corporation.
// All rights reserved.
//
// This code is licensed under the MIT License.
//
// Permission is hereby granted, free of charge, to any person obtaining a copy
// of this software and associated documentation files(the "Software"), to deal
// in the Software without restriction, including without limitation the rights
// to use, copy, modify, merge, publish, distribute, sublicense, and / or sell
// copies of the Software, and to permit persons to whom the Software is
// furnished to do so, subject to the following conditions :
//
// The above copyright notice and this permission notice shall be included in
// all copies or substantial portions of the Software.
//
// THE SOFTWARE IS PROVIDED "AS IS", WITHOUT WARRANTY OF ANY KIND, EXPRESS OR
// IMPLIED, INCLUDING BUT NOT LIMITED TO THE WARRANTIES OF MERCHANTABILITY,
// FITNESS FOR A PARTICULAR PURPOSE AND NONINFRINGEMENT. IN NO EVENT SHALL THE
// AUTHORS OR COPYRIGHT HOLDERS BE LIABLE FOR ANY CLAIM, DAMAGES OR OTHER
// LIABILITY, WHETHER IN AN ACTION OF CONTRACT, TORT OR OTHERWISE, ARISING FROM,
// OUT OF OR IN CONNECTION WITH THE SOFTWARE OR THE USE OR OTHER DEALINGS IN
// THE SOFTWARE.
package com.microsoft.identity.labapi.utilities.authentication;

import java.lang.reflect.Method;
import java.util.function.Function;
import java.util.function.Supplier;

/**
 * Resolves the PKCS#12 password used to open the Lab automation certificate.
 *
 * <p>Precedence order:
 * <ol>
 *   <li>Explicit password passed to the authentication client constructor (if non-null).</li>
 *   <li>JVM system property {@value #CERT_PASSWORD_PROPERTY}.</li>
 *   <li>Process environment variable {@value #CERT_PASSWORD_ENV_VAR}.</li>
 *   <li>Android instrumentation runner argument {@value #CERT_PASSWORD_INSTRUMENTATION_ARG}
 *       from {@code androidx.test.platform.app.InstrumentationRegistry#getArguments()}.</li>
 *   <li>Empty string ({@code ""}) for backward compatibility with password-less certificates.</li>
 * </ol>
 */
final class LabCertificatePasswordResolver {

    static final String CERT_PASSWORD_PROPERTY = "labCertPassword";
    static final String CERT_PASSWORD_ENV_VAR = "LAB_CERT_PASSWORD";
    static final String CERT_PASSWORD_INSTRUMENTATION_ARG = "labCertPassword";

    private static final String INSTRUMENTATION_REGISTRY_CLASS =
            "androidx.test.platform.app.InstrumentationRegistry";

    private LabCertificatePasswordResolver() {
        // Utility class
    }

    /**
     * Resolves the certificate password using the default runtime providers.
     *
     * @param explicitPassword explicit password supplied by the caller, or {@code null} to resolve
     *                         from runtime configuration.
     * @return non-null certificate password (empty string when none is configured).
     */
    static String resolve(final String explicitPassword) {
        return resolve(
                explicitPassword,
                System::getProperty,
                System::getenv,
                LabCertificatePasswordResolver::readInstrumentationArgument
        );
    }

    static String resolve(final String explicitPassword,
                          final Function<String, String> propertyProvider,
                          final Function<String, String> envProvider,
                          final Supplier<String> instrumentationArgProvider) {
        if (explicitPassword != null) {
            return explicitPassword;
        }

        final String systemProperty = propertyProvider.apply(CERT_PASSWORD_PROPERTY);
        if (systemProperty != null && !systemProperty.isEmpty()) {
            return systemProperty;
        }

        final String envVar = envProvider.apply(CERT_PASSWORD_ENV_VAR);
        if (envVar != null && !envVar.isEmpty()) {
            return envVar;
        }

        final String instrumentationArg = instrumentationArgProvider.get();
        if (instrumentationArg != null && !instrumentationArg.isEmpty()) {
            return instrumentationArg;
        }

        return "";
    }

    private static String readInstrumentationArgument() {
        try {
            final Class<?> registryClass = Class.forName(INSTRUMENTATION_REGISTRY_CLASS);
            final Method getArguments = registryClass.getMethod("getArguments");
            final Object bundle = getArguments.invoke(null);
            if (bundle == null) {
                return null;
            }
            final Method getString = bundle.getClass().getMethod("getString", String.class);
            final Object value = getString.invoke(bundle, CERT_PASSWORD_INSTRUMENTATION_ARG);
            return value instanceof String ? (String) value : null;
        } catch (final ReflectiveOperationException | IllegalStateException | SecurityException | LinkageError ignored) {
            // Not running inside an Android instrumentation context (e.g., pure JVM or Robolectric).
            return null;
        }
    }
}
