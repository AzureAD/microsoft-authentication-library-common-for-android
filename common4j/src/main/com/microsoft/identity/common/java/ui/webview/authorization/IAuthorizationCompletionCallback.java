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
package com.microsoft.identity.common.java.ui.webview.authorization;

import com.microsoft.identity.common.java.providers.RawAuthorizationResult;

import edu.umd.cs.findbugs.annotations.NonNull;
import edu.umd.cs.findbugs.annotations.Nullable;

/**
 * This is the callback interface to send the authorization challenge response
 * back to the activity which will implement this interface.
 * <p>
 * TODO AuthenticationActivity should implement the onChallengeResponseReceived method and call Activity.setResult() and Activity.finish() to return the UI response to the caller.
 */
public interface IAuthorizationCompletionCallback {
    /**
     * Returns the original authorization-request URL, not a navigation or continuation URL.
     * WebView hosts must provide this context for native passkey endpoint policy evaluation.
     * The policy reads it only while observation is enabled and treats unavailable context
     * as a missing endpoint rather than trusting the current navigation.
     *
     * @return the original authorization-request URL, or null if unavailable
     */
    @Nullable
    default String getOriginalAuthorizationRequestUrl() {
        return null;
    }

    /**
     * Send the authorization challenge response back to the activity.
     *
     * @param response   challenge response
     */
    void onChallengeResponseReceived(@NonNull final RawAuthorizationResult response);

    void setPKeyAuthStatus(boolean status);
}