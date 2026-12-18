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

import org.junit.Assert;
import org.junit.Test;

/**
 * Unit tests for {@link LabCertificatePasswordResolver}.
 */
public class LabCertificatePasswordResolverTest {

    @Test
    public void explicitPasswordTakesPrecedence() {
        final String resolved = LabCertificatePasswordResolver.resolve(
                "explicit-pass",
                key -> "prop-pass",
                key -> "env-pass",
                () -> "arg-pass"
        );
        Assert.assertEquals("explicit-pass", resolved);
    }

    @Test
    public void explicitEmptyPasswordIsPreserved() {
        final String resolved = LabCertificatePasswordResolver.resolve(
                "",
                key -> "prop-pass",
                key -> "env-pass",
                () -> "arg-pass"
        );
        Assert.assertEquals("", resolved);
    }

    @Test
    public void fallsBackToSystemPropertyWhenExplicitIsNull() {
        final String resolved = LabCertificatePasswordResolver.resolve(
                null,
                key -> LabCertificatePasswordResolver.CERT_PASSWORD_PROPERTY.equals(key) ? "prop-pass" : null,
                key -> "env-pass",
                () -> "arg-pass"
        );
        Assert.assertEquals("prop-pass", resolved);
    }

    @Test
    public void fallsBackToEnvVarWhenSystemPropertyIsEmpty() {
        final String resolved = LabCertificatePasswordResolver.resolve(
                null,
                key -> "",
                key -> LabCertificatePasswordResolver.CERT_PASSWORD_ENV_VAR.equals(key) ? "env-pass" : null,
                () -> "arg-pass"
        );
        Assert.assertEquals("env-pass", resolved);
    }

    @Test
    public void fallsBackToInstrumentationArgWhenEnvVarIsNull() {
        final String resolved = LabCertificatePasswordResolver.resolve(
                null,
                key -> null,
                key -> null,
                () -> "arg-pass"
        );
        Assert.assertEquals("arg-pass", resolved);
    }

    @Test
    public void fallsBackToEmptyStringWhenNothingConfigured() {
        final String resolved = LabCertificatePasswordResolver.resolve(
                null,
                key -> null,
                key -> "",
                () -> null
        );
        Assert.assertEquals("", resolved);
    }

    @Test
    public void defaultResolverReturnsEmptyStringWithoutInstrumentationOnJvm() {
        final String previous = System.getProperty(LabCertificatePasswordResolver.CERT_PASSWORD_PROPERTY);
        try {
            System.clearProperty(LabCertificatePasswordResolver.CERT_PASSWORD_PROPERTY);
            final String resolved = LabCertificatePasswordResolver.resolve(null);
            final String expected = System.getenv(LabCertificatePasswordResolver.CERT_PASSWORD_ENV_VAR);
            Assert.assertEquals(expected != null ? expected : "", resolved);
        } finally {
            if (previous != null) {
                System.setProperty(LabCertificatePasswordResolver.CERT_PASSWORD_PROPERTY, previous);
            }
        }
    }

    @Test
    public void defaultResolverReadsSystemProperty() {
        final String previous = System.getProperty(LabCertificatePasswordResolver.CERT_PASSWORD_PROPERTY);
        try {
            System.setProperty(LabCertificatePasswordResolver.CERT_PASSWORD_PROPERTY, "sysprop-secret");
            Assert.assertEquals("sysprop-secret", LabCertificatePasswordResolver.resolve(null));
        } finally {
            if (previous != null) {
                System.setProperty(LabCertificatePasswordResolver.CERT_PASSWORD_PROPERTY, previous);
            } else {
                System.clearProperty(LabCertificatePasswordResolver.CERT_PASSWORD_PROPERTY);
            }
        }
    }
}
