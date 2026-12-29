// Copyright (c) Microsoft Corporation. All rights reserved.
// Licensed under the MIT License.

package com.microsoft.identity.common.java.authapp

/**
 * Authorization query contract for the temporary old-phone guidance.
 *
 * TEMPORARY: retired when AuthUX PBI 3825572 ships.
 */
object AuthAppRestoreConstants {
    /** Query parameter appended to the initial authorization request. */
    const val QUERY_PARAM = "auth_app_restore"

    /** [QUERY_PARAM] value sent when the user does not have the old phone. */
    const val NO_OLD_PHONE = "no_old_phone"
}
