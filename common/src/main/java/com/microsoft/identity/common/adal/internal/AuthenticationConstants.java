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
package com.microsoft.identity.common.adal.internal;

import androidx.annotation.VisibleForTesting;

import com.microsoft.identity.common.internal.logging.Logger;
import com.microsoft.identity.common.java.broker.BrokerAccountDataName;

import java.nio.charset.Charset;

import lombok.AccessLevel;
import lombok.AllArgsConstructor;
import lombok.NoArgsConstructor;

/**
 * {@link AuthenticationConstants} contains all the constant value the SDK is using.
 */
@NoArgsConstructor(access = AccessLevel.PRIVATE)
public final class AuthenticationConstants {
    /**
     * The logging tag for this class.
     */
    private static final String TAG = AuthenticationConstants.class.getSimpleName();

    /**
     * ADAL package name.
     */
    public static final String ADAL_PACKAGE_NAME = "com.microsoft.aad.adal";

    /**
     * Microsoft apps family of client Id.
     */
    public static final String MS_FAMILY_ID = "1";

    /**
     * The Constant ENCODING_UTF8.
     */
    public static final String ENCODING_UTF8 = "UTF-8";

    /**
     * The Constant CHARSET_UTF8.
     */
    public static final Charset CHARSET_UTF8 = Charset.forName("UTF-8");

    /**
     * The Constant CHARSET_ASCII.
     */
    public static final Charset CHARSET_ASCII = Charset.forName("ASCII");

    /**
     * Bundle message.
     */
    public static final String BUNDLE_MESSAGE = "Message";

    /**
     * Default access token expiration time in seconds.
     */
    public static final int DEFAULT_EXPIRATION_TIME_SEC = 3600;

    /**
     * The constant label for SP800-108.
     */
    public static final String SP800_108_LABEL = "AzureAD-SecureConversation";

    /**
     * A constant for PMD to be happy with.
     */
    public static final String ONE_POINT_ZERO = "1.0";
    public static final String TWO_POINT_ZERO = "2.0";
    public static final String THREE_POINT_ZERO = "3.0";
    public static final String FOUR_POINT_ZERO = "4.0";
    public static final String FIVE_POINT_ZERO = "5.0";



    /**
     * Holding all the constant value involved in the webview.
     */
    @NoArgsConstructor(access = AccessLevel.PRIVATE)
    public static final class Browser {

        /**
         * Represents the request object used to construct request sent to authorize endpoint.
         */
        public static final String REQUEST_MESSAGE = "com.microsoft.aad.adal:BrowserRequestMessage";

        /**
         * Represents the request object returned from webview.
         */
        public static final String RESPONSE_REQUEST_INFO = "com.microsoft.aad.adal:BrowserRequestInfo";

        /**
         * Represents the error code returned from webview.
         */
        public static final String RESPONSE_ERROR_CODE = "com.microsoft.aad.adal:BrowserErrorCode";

        /**
         * Represents the error subcode returned from webview.
         */
        public static final String RESPONSE_ERROR_SUBCODE = "com.microsoft.aad.adal:BrowserErrorSubCode";

        /**
         * Represents the error message returned from webview.
         */
        public static final String RESPONSE_ERROR_MESSAGE = "com.microsoft.aad.adal:BrowserErrorMessage";

        /**
         * Represents the exception returned from webview.
         */
        public static final String RESPONSE_AUTHENTICATION_EXCEPTION = "com.microsoft.aad.adal:AuthenticationException";

        /**
         * Represents the final url that webview receives.
         */
        public static final String RESPONSE_FINAL_URL = "com.microsoft.aad.adal:BrowserFinalUrl";

        /**
         * Represents the response returned from broker.
         */
        public static final String RESPONSE = "com.microsoft.aad.adal:BrokerResponse";

        /**
         * Represent the error code of invalid request returned from webview.
         */
        public static final String WEBVIEW_INVALID_REQUEST = "Invalid request";

        /**
         * Used by LocalBroadcastReceivers to filter the intent string of request cancellation.
         */
        public static final String ACTION_CANCEL = "com.microsoft.aad.adal:BrowserCancel";

        /**
         * Used as the key to send back request id.
         */
        public static final String REQUEST_ID = "com.microsoft.aad.adal:RequestId";

        /**
         * Sub error returned by server representing the user cancel the auth flow.
         */
        public static final String SUB_ERROR_UI_CANCEL = "cancel";

        /**
         * V2 endpoint for logging the user out in browser.
         */
        public static final String LOGOUT_ENDPOINT_V2 = "https://login.microsoftonline.com/common/oauth2/v2.0/logout";

        /**
         * Go-link URL for documentation on troubleshooting common SSL, ADFS issues.
         */
        public static final String SSL_HELP_URL = "https://go.microsoft.com/fwlink/?linkid=2138180";
    }

    /**
     * Represents the constant value of oauth2 params.
     */
    @NoArgsConstructor(access = AccessLevel.PRIVATE)
    public static final class OAuth2 {

        /**
         * String of access token.
         */
        public static final String ACCESS_TOKEN = "access_token";

        /**
         * String of authority.
         */
        public static final String AUTHORITY = "authority";

        /**
         * String of authorization code.
         */
        public static final String AUTHORIZATION_CODE = "authorization_code";

        /**
         * String of client id.
         */
        public static final String CLIENT_ID = "client_id";

        /**
         * String of client secret.
         */
        public static final String CLIENT_SECRET = "client_secret";

        /**
         * String of client info.
         */
        public static final String CLIENT_INFO = "client_info";

        /**
         * String value used to indicate client_info is requested from the token endpoint.
         */
        public static final String CLIENT_INFO_TRUE = "1";

        /**
         * String of AAD version.
         */
        public static final String AAD_VERSION = "ver";

        /**
         * Constant for  v1 endpoint
         */
        public static final String AAD_VERSION_V1 = ONE_POINT_ZERO;

        /**
         * Constsnt for v2 endpoint
         */
        public static final String AAD_VERSION_V2 = TWO_POINT_ZERO;

        /**
         * String of preferred user name.
         */
        public static final String AAD_PREFERRED_USERNAME = "preferred_username";

        /**
         * String of code.
         */
        public static final String CODE = "code";

        /**
         * String of error.
         */
        public static final String ERROR = "error";

        /**
         * String of suberror.
         */
        public static final String SUBERROR = "suberror";

        /**
         * String of error description.
         */
        public static final String ERROR_DESCRIPTION = "error_description";

        /**
         * String of error codes.
         */
        public static final String ERROR_CODES = "error_codes";

        /**
         * String of expires in.
         */
        public static final String EXPIRES_IN = "expires_in";

        /**
         * String of grant type.
         */
        public static final String GRANT_TYPE = "grant_type";

        /**
         * String redirect uri.
         */
        public static final String REDIRECT_URI = "redirect_uri";

        /**
         * String of refresh token.
         */
        public static final String REFRESH_TOKEN = "refresh_token";

        /**
         * String of response type.
         */
        public static final String RESPONSE_TYPE = "response_type";

        /**
         * String of scope.
         */
        public static final String SCOPE = "scope";

        /**
         * String of state.
         */
        public static final String STATE = "state";

        /**
         * String of token type.
         */
        public static final String TOKEN_TYPE = "token_type";

        /**
         * String of http web response body.
         */
        public static final String HTTP_RESPONSE_BODY = "response_body";

        /**
         * String of http web response headers.
         */
        public static final String HTTP_RESPONSE_HEADER = "response_headers";

        /**
         * String of http web response status code.
         */
        public static final String HTTP_STATUS_CODE = "status_code";

        /**
         * String of id token.
         */
        public static final String ID_TOKEN = "id_token";

        /**
         * String of sub in the id token.
         */
        public static final String ID_TOKEN_SUBJECT = "sub";

        /**
         * String of tenant id in the id token.
         */
        public static final String ID_TOKEN_TENANTID = "tid";

        /**
         * String of UPN in the id token claim.
         */
        public static final String ID_TOKEN_UPN = "upn";

        /**
         * String of given name in the id token claim.
         */
        public static final String ID_TOKEN_GIVEN_NAME = "given_name";

        /**
         * String of family name in the id token claim.
         */
        public static final String ID_TOKEN_FAMILY_NAME = "family_name";

        /**
         * String of unique name.
         */
        public static final String ID_TOKEN_UNIQUE_NAME = "unique_name";

        /**
         * String of email in the id token.
         */
        public static final String ID_TOKEN_EMAIL = "email";

        /**
         * String of identity provider in the id token claim.
         */
        public static final String ID_TOKEN_IDENTITY_PROVIDER = "idp";

        /**
         * String of oid in the id token claim.
         */
        public static final String ID_TOKEN_OBJECT_ID = "oid";

        /**
         * String of password expiration in the id token claim.
         */
        public static final String ID_TOKEN_PASSWORD_EXPIRATION = "pwd_exp";

        /**
         * String of password change url in the id token claim.
         */
        public static final String ID_TOKEN_PASSWORD_CHANGE_URL = "pwd_url";

        /**
         * String of FoCI field returned in the JSON response from token endpoint.
         */
        public static final String ADAL_CLIENT_FAMILY_ID = "foci";

        /**
         * String of has_chrome sent as extra query param to hide back button in the webview.
         */
        public static final String HAS_CHROME = "haschrome";

        /**
         * String for extended expiration time.
         */
        public static final String EXT_EXPIRES_IN = "ext_expires_in";

        /**
         * String for claims.
         */
        public static final String CLAIMS = "claims";

        /**
         * String as JSON key to send client capabilities.
         */
        public static final String CLIENT_CAPABILITIES_CLAIMS_LIST = "xms_cc";

        /**
         * String as JSON key to send access token claims.
         */
        public static final String CLIENT_CAPABILITY_ACCESS_TOKEN = "access_token";

        /**
         * String for cloud instance host name.
         */
        public static final String CLOUD_INSTANCE_HOST_NAME = "cloud_instance_host_name";
        /**
         * session key JWE.
         */
        public static final String SESSION_KEY_JWE = "session_key_jwe";

        /**
         * String as Query parameter key to send a V1 request to V2 endpoint
         */
        public static final String IT_VER_PARAM = "itver";
    }

    /**
     * Represents the constants value for Active Directory.
     */
    @NoArgsConstructor(access = AccessLevel.PRIVATE)
    public static final class AAD {

        /**
         * AAD OAuth2 extension strings.
         */
        public static final String RESOURCE = "resource";

        /**
         * String of authorization uri.
         */
        public static final String AUTHORIZATION_URI = "authorization_uri";

        /**
         * AAD Oauth2 string of realm.
         */
        public static final String REALM = "realm";

        /**
         * String of login hint.
         */
        public static final String LOGIN_HINT = "login_hint";

        /**
         * String of access denied.
         */
        public static final String WEB_UI_CANCEL = "access_denied";

        /**
         * String of correlation id.
         */
        public static final String CORRELATION_ID = "correlation_id";

        /**
         * String of client request id.
         */
        public static final String CLIENT_REQUEST_ID = "client-request-id";

        /**
         * String of return client request id.
         */
        public static final String RETURN_CLIENT_REQUEST_ID = "return-client-request-id";

        /**
         * String of prompt.
         */
        public static final String QUERY_PROMPT = "prompt";

        /**
         * String of prompt behavior as always.
         */
        public static final String QUERY_PROMPT_VALUE = "login";

        /**
         * String of prompt behavior as refresh session.
         */
        public static final String QUERY_PROMPT_REFRESH_SESSION_VALUE = "refresh_session";

        /**
         * String of ADAL platform.
         */
        public static final String ADAL_ID_PLATFORM = "x-client-SKU";

        /**
         * String of ADAL version.
         */
        public static final String ADAL_ID_VERSION = com.microsoft.identity.common.java.AuthenticationConstants.SdkPlatformFields.VERSION;

        /**
         * String of ADAL id CPU.
         */
        public static final String ADAL_ID_CPU = "x-client-CPU";

        /**
         * String of client app os version.
         */
        public static final String ADAL_ID_OS_VER = "x-client-OS";

        /**
         * String of ADAL ID DM.
         */
        public static final String ADAL_ID_DM = "x-client-DM";

        /**
         * String of platform value for the sdk.
         */
        public static final String ADAL_ID_PLATFORM_VALUE = "Android";

        /**
         * String for request id returned from Evo.
         **/
        public static final String REQUEST_ID_HEADER = "x-ms-request-id";

        /**
         * String for the broker version.
         */
        public static final String ADAL_BROKER_VERSION = "x-client-brkrver";

        /**
         * String for the host app name
         */
        public static final String APP_PACKAGE_NAME = "x-app-name";

        /**
         * String for the host app version
         */
        public static final String APP_VERSION = "x-app-ver";
    }

    /**
     * Represents the constants value for the SwitchBrowser protocol.
     */
    @NoArgsConstructor(access = AccessLevel.PRIVATE)
    public static final class SWITCH_BROWSER {

        /**
         * Path used on the broker redirect url to indicate the resume of the switch browser flow.
         */
        public static final String RESUME_PATH = "switch_browser_resume";

        /**
         * Path used on the broker redirect url to indicate the start of the switch browser flow.
         */
        public static final String REQUEST_PATH = "switch_browser";

        /**
         * String Query parameter key to indicate support for SWITCH_BROWSER protocol.
         */
        public static final String SWITCH_BROWSER_EXTRA_QUERY_PARAM = "switch_browser";

        /**
         * String Query parameter key for the purpose token.
         */
        public static final String CODE = "code";

        /**
         * String Query parameter key for the switchBrowser action uri.
         */
        public static final String ACTION_URI = "action_uri";

        /**
         * String Query parameter key for the state blob.
         */
        public static final String STATE = "state";

        /**
         * Intent extra key indicating a resume request from the browser redirect.
         */
        public static final String RESUME_REQUEST = "resume_request";
    }

    /**
     * Represents the constants for broker.
     */
    @NoArgsConstructor(access = AccessLevel.PRIVATE)
    public static final class Broker {

        /**
         * Broker feature with multi-user.
         */
        public static final String BROKER_FEATURE_MULTI_USER = "broker.feature.multi.user";

        /**
         * Broker request id.
         */
        public static final int BROKER_REQUEST_ID = 1177;

        /**
         * String for broker request.
         */
        public static final String BROKER_REQUEST = "com.microsoft.aadbroker.adal.broker.request";

        /**
         * String for broker request resume.
         */
        public static final String BROKER_REQUEST_RESUME = "com.microsoft.aadbroker.adal.broker.request.resume";

        /**
         * String for broker return JSON.
         */
        public static final String BROKER_RETURN_JSON = "broker.json";

        /**
         * String of account initial name.
         */
        public static final String ACCOUNT_INITIAL_NAME = "aad";

        /**
         * String of background request message.
         */
        public static final String BACKGROUND_REQUEST_MESSAGE = "background.request";

        /**
         * String of account default.
         */
        public static final String ACCOUNT_DEFAULT_NAME = "Default";

        /**
         * String of broker version.
         */
        public static final String BROKER_VERSION = "broker.version";

        /**
         * String of broker log upload result.
         */
        public static final String UPLOAD_BROKER_LOGS_RESULT = "upload_broker_logs_result";

        /**
         * String of broker package name.
         */
        public static final String BROKER_PACKAGE_NAME = "broker.package.name";

        /**
         * String of broker AccountChooserActivity name.
         */
        public static final String BROKER_ACTIVITY_NAME = "broker.activity.name";

        /**
         * The Msal-To-Broker protocol name.
         */
        public static final String MSAL_TO_BROKER_PROTOCOL_NAME = "msal.to.broker";

        /**
         * The newest Msal-To-Broker protocol version.
         *
         * @see <a href="https://identitydivision.visualstudio.com/DevEx/_git/AuthLibrariesApiReview?path=/%5BAndroid%5D%20Broker%20API/broker_protocol_versions.md">Android Auth Broker Protocol Versions</a>
         */
        public static final String LATEST_MSAL_TO_BROKER_PROTOCOL_VERSION_CODE = "20.0";

        /**
         * The maximum msal-to-broker protocol version known by clients such as MSAL Android.
         */
        public static final String CLIENT_MAX_PROTOCOL_VERSION = LATEST_MSAL_TO_BROKER_PROTOCOL_VERSION_CODE;

        /**
         * The maximum broker protocol version known by Broker. This is a default value that can be
         * used by the broker, however, broker may choose to override this value and use a higher
         * value during handshake based on a flight.
         */
        public static final String DEFAULT_MAX_BROKER_PROTOCOL_VERSION = "13.0";

        /**
         * A client id for requesting the SSO token.
         */
        public static final String SSO_TOKEN_CLIENT_ID = "broker.sso.clientId";

        /**
         * The key indicating that this is an ssoUrl parameter in a Bundle.
         */
        public static final String BROKER_SSO_URL_KEY = "ssoUrl";

        /**
         * The key indicating that this is a flight map parameter in a Bundle.
         */
        /**
         * The key indicating that this is an ssoUrl parameter in a Bundle.
         */
        public static final String BROKER_FLIGHT_MAP_KEY = "broker.flight.map";

        /**
         * The BrokerAPI-To-Broker protocol name.
         */
        public static final String BROKER_API_TO_BROKER_PROTOCOL_NAME = "broker.api.to.broker";

        /**
         * The newest BrokerAPI-To-Broker protocol version.
         */
        public static final String BROKER_API_TO_BROKER_PROTOCOL_VERSION_CODE = computeMaxHostBrokerProtocol();

        @VisibleForTesting
        public static String computeMaxHostBrokerProtocol() {
            String stringVersion = BrokerContentProvider.VERSION_1;
            float protocolVersion = 1.0f;
            for (final BrokerContentProvider.API api : BrokerContentProvider.API.values()) {
                final String version = api.getBrokerVersion();
                if (version != null) {
                    try {
                        final float candVersion = Float.parseFloat(version);
                        if (candVersion > protocolVersion) {
                            protocolVersion = candVersion;
                            stringVersion = version;
                        }
                    } catch (final NumberFormatException nfe) {
                        Logger.error(TAG + ":<static initialization>", "Invalid value for protocol version", nfe);
                    }
                }
            }
            return stringVersion;
        }

        /**
         * The key of maximum broker protocol version that client advertised.
         */
        public static final String CLIENT_ADVERTISED_MAXIMUM_BP_VERSION_KEY = "broker.protocol.version.name";

        /**
         * The key of minimum broker protocol version the client requires.
         * Broker will reject the request (in hello()) if its current version is older than its client's minimum version.
         */
        public static final String CLIENT_CONFIGURED_MINIMUM_BP_VERSION_KEY = "required.broker.protocol.version.name";

        /**
         * The key of negotiated broker protocol version between broker client and broker service.
         */
        public static final String NEGOTIATED_BP_VERSION_KEY = "common.broker.protocol.version.name";

        /**
         * Code of the error that occurs as a result of MSAL-Broker protocol handshake (hello()).
         */
        public static final String HELLO_ERROR_CODE = "error";

        /**
         * Description of the error that occurs as a result of MSAL-Broker protocol handshake (hello()).
         */
        public static final String HELLO_ERROR_MESSAGE = "error_description";

        /**
         * The Boolean to send when FOCI apps are allowed to construct accounts from PRT id token in getAccounts.
         */
        public static final String CAN_FOCI_APPS_CONSTRUCT_ACCOUNTS_FROM_PRT_ID_TOKEN_KEY = "can.construct.accounts.from.prt.id.token";

        /**
         * The Boolean to send when LTW app wants to know if an MSA account is backed up to blockstore in getAccounts API call.
         */
        public static final String SHOULD_POPULATE_IF_MSA_ACCOUNT_IS_BACKED_UP_KEY = "should.populate.if.msa.account.is.backed.up.key";

        /**
         * String of broker protocol version with PRT support.
         */
        public static final String BROKER_PROTOCOL_VERSION = "v2";

        /**
         * String of broker skip cache.
         */
        public static final String BROKER_SKIP_CACHE = "skip.cache";

        /**
         * String of broker result returned.
         */
        public static final String BROKER_RESULT_RETURNED = "broker.result.returned";

        /**
         * String of broker redirect URI.
         */
        public static final String BROKER_REDIRECT_URI = "urn:ietf:wg:oauth:2.0:oob";

        /**
         * String for new broker redirect URI.
         */
        public static final String NEW_BROKER_REDIRECT_URI = "msauth://Microsoft.AAD.BrokerPlugin";

        /**
         * Authtoken type string.
         */
        public static final String AUTHTOKEN_TYPE = "adal.authtoken.type";

        /**
         * String of broker final url.
         */
        public static final String BROKER_FINAL_URL = "adal.final.url";

        /**
         * String of the default browser package name.
         */
        public static final String DEFAULT_BROWSER_PACKAGE_NAME = "default.browser.package.name";

        /**
         * String of account initial request.
         */
        public static final String ACCOUNT_INITIAL_REQUEST = "account.initial.request";

        /**
         * String of account client id key.
         */
        public static final String ACCOUNT_CLIENTID_KEY = "account.clientid.key";

        /**
         * String of account client secret key.
         */
        public static final String ACCOUNT_CLIENT_SECRET_KEY = "account.client.secret.key";

        /**
         * String of account correlation id.
         */
        public static final String ACCOUNT_CORRELATIONID = "account.correlationid";

        /**
         * String of account prompt.
         */
        public static final String ACCOUNT_PROMPT = "account.prompt";

        /**
         * String of account extra query param.
         */
        public static final String ACCOUNT_EXTRA_QUERY_PARAM = "account.extra.query.param";

        /**
         * String of account claims.
         */
        public static final String ACCOUNT_CLAIMS = "account.claims";

        /**
         * Indicates whether the broker should bypass the accountmanager cache and use the refresh artiface (RT, FRT, PRT) to refresh access token.
         */
        public static final String BROKER_FORCE_REFRESH = "force.refresh";

        /**
         * String of account login hint.
         */
        public static final String ACCOUNT_LOGIN_HINT = "account.login.hint";

        /**
         * String of account resource.
         */
        public static final String ACCOUNT_RESOURCE = "account.resource";

        /**
         * String of account redirect.
         */
        public static final String ACCOUNT_REDIRECT = "account.redirect";

        /**
         * String of account authority.
         */
        public static final String ACCOUNT_AUTHORITY = "account.authority";

        /**
         * String of account authority.
         */
        public static final String REQUEST_AUTHORITY = "request.authority";

        /**
         * String of account refresh token.
         */
        public static final String ACCOUNT_REFRESH_TOKEN = "account.refresh.token";

        /**
         * String of account access token.
         */
        public static final String ACCOUNT_ACCESS_TOKEN = "account.access.token";

        /**
         * String of token expiration data for the broker account.
         */
        public static final String ACCOUNT_EXPIREDATE = "account.expiredate";

        /**
         * String of token result for the broker account.
         */
        public static final String ACCOUNT_RESULT = "account.result";

        /**
         * String of account remove tokens.
         */
        public static final String ACCOUNT_REMOVE_TOKENS = "account.remove.tokens";

        /**
         * String of account remove token value.
         */
        public static final String ACCOUNT_REMOVE_TOKENS_VALUE = "account.remove.tokens.value";

        /**
         * String of multi resource refresh token.
         */
        public static final String MULTI_RESOURCE_TOKEN = "account.multi.resource.token";

        /**
         * String of key for account name.
         */
        public static final String FLIGHT_INFO = "com.microsoft.identity.broker.flights";

        /**
         * String with json-formatted account object.
         */
        public static final String ACCOUNT = "account.object";

        /**
         * String of key for account name.
         */
        public static final String ACCOUNT_NAME = "account.name";

        /**
         * String of key for local account id.
         */
        public static final String ACCOUNT_LOCAL_ACCOUNT_ID = BrokerAccountDataName.ACCOUNT_LOCAL_ACCOUNT_ID;

        /**
         * String of key for home account id.
         */
        public static final String ACCOUNT_HOME_ACCOUNT_ID = BrokerAccountDataName.ACCOUNT_HOME_ACCOUNT_ID;

        /**
         * String of key for account id token.
         */
        public static final String ACCOUNT_IDTOKEN = BrokerAccountDataName.ACCOUNT_IDTOKEN;

        /**
         * String of key for user id.
         */
        public static final String ACCOUNT_USERINFO_USERID = BrokerAccountDataName.ACCOUNT_USERINFO_USERID;

        /**
         * String of key for user id list.
         */
        public static final String ACCOUNT_USERINFO_USERID_LIST = BrokerAccountDataName.ACCOUNT_USERINFO_USERID_LIST;

        /**
         * String of key for given name.
         */
        public static final String ACCOUNT_USERINFO_GIVEN_NAME = BrokerAccountDataName.ACCOUNT_USERINFO_GIVEN_NAME;

        /**
         * String of key for family name.
         */
        public static final String ACCOUNT_USERINFO_FAMILY_NAME = BrokerAccountDataName.ACCOUNT_USERINFO_FAMILY_NAME;

        /**
         * String of key for identity provider.
         */
        public static final String ACCOUNT_USERINFO_IDENTITY_PROVIDER = BrokerAccountDataName.ACCOUNT_USERINFO_IDENTITY_PROVIDER;

        /**
         * String of key for displayable id.
         */
        public static final String ACCOUNT_USERINFO_USERID_DISPLAYABLE = BrokerAccountDataName.ACCOUNT_USERINFO_USERID_DISPLAYABLE;

        /**
         * String of key for tenant id.
         */
        public static final String ACCOUNT_USERINFO_TENANTID = BrokerAccountDataName.ACCOUNT_USERINFO_TENANTID;

        /**
         * String of key for environment.
         */
        public static final String ACCOUNT_USERINFO_ENVIRONMENT = BrokerAccountDataName.ACCOUNT_USERINFO_ENVIRONMENT;

        /**
         * String of key for authority type.
         */
        public static final String ACCOUNT_USERINFO_AUTHORITY_TYPE = BrokerAccountDataName.ACCOUNT_USERINFO_AUTHORITY_TYPE;

        /**
         * String of key for account id token record.
         */
        public static final String ACCOUNT_USERINFO_ID_TOKEN = BrokerAccountDataName.ACCOUNT_USERINFO_ID_TOKEN;

        /**
         * String of key for adal version.
         */
        public static final String ADAL_VERSION_KEY = "adal.version.key";

        /**
         * String of key for UIDs in the cache.
         */
        public static final String ACCOUNT_UID_CACHES = "account.uid.caches";

        /**
         * String of key for adding new account.
         */
        public static final String ACCOUNT_ADD_NEW = "account.add.new";

        /**
         * String of key for resolving account interruption.
         */
        public static final String ACCOUNT_RESOLVE_INTERRUPT = "account.resolve.interrupt";

        /**
         * String of key for user data prefix.
         */
        public static final String USERDATA_PREFIX = "userdata.prefix";

        /**
         * String of key for UID key.
         */
        public static final String USERDATA_UID_KEY = "calling.uid.key";

        /**
         * String of key for user data broker RT.
         */
        public static final String USERDATA_BROKER_RT = BrokerAccountDataName.USERDATA_BROKER_RT;

        /**
         * String of key for user data broker PRT, RT.
         */
        public static final String USERDATA_BROKER_PRT_RT = "userdata.broker.prt.rt";

        /**
         * String of key for user data broker PRT session key.
         */
        public static final String USERDATA_BROKER_PRT_SESSION_KEY = "userdata.broker.prt.session.key";

        /**
         * String of key for caller cache keys.
         */
        public static final String USERDATA_CALLER_CACHEKEYS = "userdata.caller.cachekeys";

        /**
         * String of caller cache key delimiter.
         */
        public static final String CALLER_CACHEKEY_PREFIX = "|";

        /**
         * String for pkeyauth sent in user agent string.
         */
        public static final String CLIENT_TLS_NOT_SUPPORTED = " PKeyAuth/1.0";

        /**
         * String of challenge request header.
         */
        public static final String CHALLENGE_REQUEST_HEADER = "WWW-Authenticate";

        /**
         * String of challenge response header.
         */
        public static final String CHALLENGE_RESPONSE_HEADER = "Authorization";

        /**
         * String of challenge response type.
         */
        public static final String CHALLENGE_RESPONSE_TYPE = "PKeyAuth";

        /**
         * String of challenge response token.
         */
        public static final String CHALLENGE_RESPONSE_TOKEN = "AuthToken";

        /**
         * String of challenge response context.
         */
        public static final String CHALLENGE_RESPONSE_CONTEXT = "Context";

        /**
         * String of authorization code grants via Proof Key for Code Exchange (PKCE).
         */
        public static final String PKCE_CHALLENGE = "PkceChallenge";

        /**
         * Certificate authorities are passed with delimiter.
         */
        public static final String CHALLENGE_REQUEST_CERT_AUTH_DELIMETER = ";";

        /**
         * Broker Host app package name.
         */
        public static final String BROKER_HOST_APP_PACKAGE_NAME = "com.microsoft.identity.testuserapp";

        /**
         * OneAuth Test App package name.
         */
        public static final String ONEAUTH_TEST_APP_PACKAGE_NAME = "com.msft.oneauth.testapp";

        /**
         * Mock AuthApp package name.
         */
        public static final String MOCK_AUTH_APP_PACKAGE_NAME = "com.microsoft.mockauthapp";

        /**
         * Signing certificate thumbprint of MockAuthApp (signed with debug broker keystore key).
         * Generated with SHA-512.
         */
        public static final String MOCK_AUTH_APP_SIGNATURE_SHA512 = "QhjKSYYD31K7+C4q4Mpd08crE0LN/3GgnKVVuej4JWckUTc0Wp/i//LWLQnANaWiAjdESJJrjavu0cE6hkQihQ==";

        /**
         * Mock CP package name.
         */
        public static final String MOCK_CP_PACKAGE_NAME = "com.microsoft.mockcp";

        /**
         * Signing certificate thumbprint of MockCP (signed with debug broker keystore key).
         * Generated with SHA-512.
         */
        public static final String MOCK_CP_SIGNATURE_SHA512 = "EZ2RCcsmf869Ec41PgHHnFdI0MgmVsADFFy8AtcfEKsjD1YAPtKxCMZVdT+y+K1IWRnPk4Lf2PUAcL5N49OqAA==";

        /**
         * Mock LTW package name.
         */
        public static final String MOCK_LTW_PACKAGE_NAME = "com.microsoft.mockltw";

        /**
         * Signing certificate thumbprint of MockLTW (signed with debug broker keystore key).
         * Generated with SHA-512.
         */
        public static final String MOCK_LTW_SIGNATURE_SHA512 = "felxzv/rpqa69dOADXVVKnawk5x8snBW2k/kDxzQLVkbcdzAvrGm8gcBRItzUGIQTupHCTWksN6WBGbn+b0KIA==";

        /**
         * Intune app package name.
         */
        public static final String INTUNE_APP_PACKAGE_NAME = "com.microsoft.intune";

        /**
         * Azure Authenticator app package name.
         */
        public static final String AZURE_AUTHENTICATOR_APP_PACKAGE_NAME = "com.azure.authenticator";

        /**
         * Intune Company Portal app package name.
         */
        public static final String COMPANY_PORTAL_APP_PACKAGE_NAME = "com.microsoft.windowsintune.companyportal";

        /**
         * Signing certificate thumbprint of the PROD-signed Intune Company portal app.
         * Generated with SHA-1.
         *
         * Deprecated. Used in legacy tests only.
         */
        @Deprecated
        public static final String COMPANY_PORTAL_APP_RELEASE_SIGNATURE = "1L4Z9FJCgn5c0VLhyAxC5O9LdlE=";

        /**
         * Signing certificate thumbprint of the DEBUG-signed Intune Company portal app.
         * Generated with SHA-512.
         */
        public static final String COMPANY_PORTAL_APP_DEBUG_SIGNATURE_SHA512 = "oIuNoUwMsxC10VneTQXnt/GXN+Pjqd6mpOKEMF/cH3i06K93TZMBWq+fHN/zt4zUe/W6zGj6YLymd1/tGuypNQ==";


        /**
         * Signing certificate thumbprint of the RELEASE-signed Intune Company portal app.
         * Generated with SHA-512.
         */
        public static final String SHARED_INTUNE_RELEASE_SIGNATURE_SHA512 = "jPpMoaNvcxSLMX4yG4C3Gf86rtTqh33SqpuRKg4WOP+MnnpA52zZgvKLW76U4Cqqf68iaBk9W7k/jhciiSAtgQ==";

        /**
         * Signing certificate thumbprint of the PROD-signed Intune Company portal app.
         * Generated with SHA-512.
         */
        public static final String COMPANY_PORTAL_APP_RELEASE_SIGNATURE_SHA512 = SHARED_INTUNE_RELEASE_SIGNATURE_SHA512;

        /**
         * Signing certificate thumbprint of the RELEASE-signed Microsoft Intune app.
         * Generated with SHA-512.
         */
        public static final String INTUNE_APP_SHA512_RELEASE_SIGNATURE = SHARED_INTUNE_RELEASE_SIGNATURE_SHA512;

        /**
         * Signing certificate thumbprint of the PROD-signed Intune AOSP Agent app.
         * Generated with SHA-512.
         */
        public static final String INTUNE_AOSP_AGENT_RELEASE_SIGNATURE = SHARED_INTUNE_RELEASE_SIGNATURE_SHA512;

        /**
         * Signing certificate thumbprint of the DEBUG-signed Intune AOSP Agent app.
         */
        public static final String INTUNE_AOSP_AGENT_DEBUG_SIGNATURE = "P+9aBy/EDfZVqtyeHWaLWpyklznLb4FkhAbjPHe/pHLa084vhjZdGEb9z7Fef9OghQqYmMfg3T8QqW8gMHfGyA==";

        /**
         * Signing certificate thumbprint of the edge apps.
         */
        public static final String SHARED_EDGE_SIGNATURE = "Ivy+Rk6ztai/IudfbyUrSHugzRqAtHWslFvHT0PTvLMsEKLUIgv7ZZbVxygWy/M5mOPpfjZrd3vOx3t+cA6fVQ==";

        /**
         * Signing certificate thumbprint of the PROD-signed Microsoft Edge app.
         * Generated with SHA-512.
         */
        public static final String  ONE_AUTH_TEST_APP_SIGNATURE = "3V1mY6V7xXG5h0jz6KX1K5e4Z1k3q5V7y8Z9a0b1c2d3e4f5g6h7i8j9k0l1m2n3o4p5q6r7s8t9u0v1w2x3y4z5a6b7c8d9e0f1";

        /**
         * Signing certificate thumbprint of the PROD-signed Microsoft Authenticator app.
         * Generated with SHA-512.
         */
        public static final String AZURE_AUTHENTICATOR_APP_RELEASE_SIGNATURE_SHA512 = "Gu8CuaYmSV5CHWd6dz3tGPXIE+YTalCVIXi5lEBXpvUgsMKoHbU9Rqou3WNRNU1tsz8pvEADTCCJ5f02fbw9qw==";

        /**
         * Signing certificate thumbprint of the DEBUG-signed Microsoft Authenticator app.
         * Generated with SHA-512.
         */
        public static final String AZURE_AUTHENTICATOR_APP_DEBUG_SIGNATURE_SHA512 = "pdAtoxfsEwbpQsIaua5Uobl5AQEjqt40aPXI7UY1lIW0NTmg0G4jHQ5T5mujSjjU06q4mEHs5hb6z/Mr0PNlmQ==";

        /**
         * Signing certificate thumbprint of the Broker Host app.
         * Generated with SHA-512.
         */
        public static final String BROKER_HOST_APP_SIGNATURE_SHA512 = "xxAk8S05zu0Nkce+X2J6IKJ2e7YE4F9ZorZj0YnYUQ2vw8vLc8VGGOqJdTnVySbbcy9VY8UDbOfeOETSErYllw==";

        /**
         * Signing certificate thumbprint of the OneAuth Test App.
         * Generated with SHA-512.
         */
        public static final String ONEAUTH_TEST_APP_SIGNATURE_SHA512 = "iPULpH0pq8ms1Qy7cOzGsVRQN7/zW4IbW+UKcajvtrTrzM5o5VcaghNEA1Ho4Wq7ay0efqqJcalxa8eHxVnHKA==";

        /**
         * Package name of the Link To Windows app.
         */
        public static final String LTW_APP_PACKAGE_NAME = "com.microsoft.appmanager";

        /**
         * Signing certificate thumbprint of the PROD-signed Link To Windows app.
         * Generated with SHA-512.
         */
        public static final String LTW_APP_SHA512_RELEASE_SIGNATURE = "WhUdh04ZkQLmNb//lKmohyqDdPMWXHcI0O3AvoLMtgF/smnED4r+Vguvgj6d4QG77Jl3avUKt6LeqF2TJPZVzg==";

        /**
         * Signing certificate thumbprint of the DEBUG-signed Link To Windows app.
         * Generated with SHA-512.
         */
        public static final String LTW_APP_SHA512_DEBUG_SIGNATURE = "5PAhhZNSRRvq7vpTT5vrYJbSLh05AU8USf7oUTS239PEltebX87uGN7GhAe5244lJepwZ5RU4vu8N6ospXVOlg==";

        /**
         * Signing certificate thumbprint of the DEBUG-signed Microsoft Intune app.
         * Generated with SHA-512.
         */
        public static final String INTUNE_APP_SHA512_DEBUG_SIGNATURE = "F+Tat7A/mlOJCzRYEmj9DgLRHU2Nb0VSQjgZEyAehqW9+cOT0oYjkT/fa33hYcVMwUzaSy0hUOVt9KQtyFRnVQ==";

        /**
         * Teams IP Phones (Sakurai devices) is supported by Intune, but does not have a back button nor browser.
         * The only supported detection of this phone is the application install state.
         * The Microsoft Intune app depends on the browser opening the fwlink, and in the app manifest registers to handle the URL.
         * In the 1906 both apps will be installed on COBO devices, but the MDM CA link must open the browser to then open Microsoft Intune.
         * On IP Phones devices (without a browser) the Company Portal must be launched.
         * App name of Teams Phone app to detect it for the MDM Device CA redirect.
         */
        public static final String IPPHONE_APP_PACKAGE_NAME = "com.microsoft.skype.teams.ipphone";

        /**
         * Signing certificate thumbprint of the PROD-signed Teams IP Phones (Sakurai devices).
         *
         * Teams IP Phones (Sakurai devices) is supported by Intune, but does not have a back button nor browser.
         * The only supported detection of this phone is the application install state.
         * App signature of Teams Phone app to detect it for the MDM Device CA redirect.
         */
        public static final String IPPHONE_APP_SHA512_RELEASE_SIGNATURE = "iPULpH0pq8ms1Qy7cOzGsVRQN7/zW4IbW+UKcajvtrTrzM5o5VcaghNEA1Ho4Wq7ay0efqqJcalxa8eHxVnHKA==";

        /**
         * Signing certificate thumbprint of the DEBUG-signed Teams IP Phones (Sakurai devices)
         * to unblock any teams local debug development.
         */
        public static final String IPPHONE_APP_SHA512_DEBUG_SIGNATURE = "FOoI98kyj+dXPZYW191TjF6017ljKj47G+RCQPYjIcXD7uhhTpw7pqznTABB0ZjB1/DZetRgr284pyLumvXN6A==";

        /**
         * The value for pkeyauth redirect.
         */
        public static final String PKEYAUTH_REDIRECT = "urn:http-auth:PKeyAuth";

        /**
         * Value of pkeyauth sent in the header.
         */
        public static final String CHALLENGE_TLS_INCAPABLE = "x-ms-PKeyAuth";

        /**
         * Value of supported pkeyauth version.
         */
        public static final String CHALLENGE_TLS_INCAPABLE_VERSION = ONE_POINT_ZERO;

        /**
         * Broker redirect prefix.
         */
        public static final String REDIRECT_PREFIX = "msauth";

        /**
         * Suffix for global AAD urls
         */
        public static final String AAD_GLOBAL_URL_HOST_SUFFIX = ".microsoftonline.com";

        /**
         * Suffix for China AAD urls
         */
        public static final String AAD_CHINA_URL_HOST_SUFFIX = ".microsoftonline.cn";

        /**
         * Suffix for US AAD urls
         */
        public static final String AAD_US_URL_HOST_SUFFIX = ".microsoftonline.us";

        /**
         * Suffix for Intune MDM urls
         */
        public static final String AAD_INTUNE_MDM_URL_HOST_SUFFIX = ".microsoft.com";

        /**
         * Suffix for MSA urls
         */
        public static final String MSA_URL_HOST_SUFFIX = ".live.com";

        /**
         * Encoded delimiter for redirect.
         */
        public static final Object REDIRECT_DELIMETER_ENCODED = "%2C";

        /**
         * Prefix of redirect to open external browser.
         */
        public static final String BROWSER_EXT_PREFIX = "browser://";

        /**
         * Prefix in the redirect for installing broker apps.
         */
        public static final String BROWSER_EXT_INSTALL_PREFIX = "msauth://";

        /**
         * Prefix in the redirect from WebCP.
         */
        public static final String BROWSER_EXT_WEB_CP = "companyportal://";

        /**
         * The URI for the Amazon app.
         */
        public static final String AMAZON_APP_REDIRECT_PREFIX = "aea://";

        /**
         * Custom URI scheme for OpenID Verifiable Credentials.
         */
        public static final String OPENID_VC_SCHEME = "openid-vc";

        /**
         * Custom URI scheme prefix for OpenID Verifiable Credentials.
         * WebView cannot load this scheme natively; it must be intercepted and
         * forwarded to an external handler (wallet app) via an ACTION_VIEW intent.
         */
        public static final String OPENID_VC_SCHEME_PREFIX = OPENID_VC_SCHEME + "://";

        /**
         * Prefix for the Authenticator MFA linking.
         */
        public static final String AUTHENTICATOR_MFA_LINKING_PREFIX = "microsoft-authenticator://activatemfa";

        /**
         * Path for the Authenticator app activation Android App Link.
         * This is the HTTPS-based app link used by eSTS to launch the Authenticator app
         * for MFA account pairing (e.g., https://login.microsoftonline.com/authenticatorApp/activateAccount).
         */
        public static final String AUTHENTICATOR_APP_LINK_ACTIVATION_PATH = "/authenticatorapp/activateaccount";

        /**
         * Redirect URL from WebCP that should launch the Intune Company Portal app.
         */
        public static final String WEBCP_LAUNCH_COMPANY_PORTAL_URL = BROWSER_EXT_WEB_CP + "enrollment";

        /**
         * Redirect URL from WebCP that should launch the enrollment flow.
         */
        public static final String WEBCP_ENROLLMENT_URL = "https://enterprise.google.com/android/enroll";

        /**
         * WebCP clientId.
         */
        public static final String WEBCP_CLIENT_ID  = "74bcdadc-2fdc-4bb3-8459-76d06952a0e9";

        /**
         * A query param indicating that this is an intune device CA link.
         */
        public static final String BROWSER_DEVICE_CA_URL_QUERY_STRING_PARAMETER = "&ismdmurl=1";

        /**
         * The scheme for HTTPS URLs.
         */
        public static final String HTTPS_SCHEME = "https";

        /**
         * Activity name to launch company portal.
         */
        public static final String COMPANY_PORTAL_APP_LAUNCH_ACTIVITY_NAME = Broker.COMPANY_PORTAL_APP_PACKAGE_NAME + ".views.SplashActivity";

        public static final String SSO_NONCE_PARAMETER = "sso_nonce";

        /**
         * Prefix for intent-based URIs. This is typically used to construct or parse
         * intent URIs that are used for inter-app communication or deep linking.
         */
        public static final String INTENT_PREFIX = "intent://";

        /**
         * PRT nonce.
         */
        public static final String PRT_NONCE = "nonce";

        /**
         * Compact ES256 JWT expected by the current native PSI caller and Broker implementation.
         *
         * <p>The wire value is three Base64URL-without-padding JWS segments:
         * {@code header.payload.signature}. The PSI credential signs the ASCII
         * {@code header.payload}; the signature segment contains the 64-byte JOSE {@code R || S}
         * encoding, not the DER signature returned by the signing API. The header's {@code kid}
         * retains the original registered credential identifier without re-encoding.
         *
         * <p>This is not an envelope for FIDO {@code signature}, {@code auth_data} and
         * {@code clientDataJSON} fields, nor a signature over
         * {@code authenticatorData || SHA256(clientDataJSON)}.
         * Broker's {@code NativePsiPrtProofBuilder} validates the current compact shape and
         * bindings; {@code NativePsiPrtRecoveryProtocol} places the unchanged string in the
         * {@code assertion} claim of a separate WPJ device-key-signed RS256 JWT-bearer request.
         * That implementation does not map this value into a {@code fido_signature} request.
         *
         * <p>Synthetic decoded example (illustrative values, not a valid or reusable assertion):
         * <pre>
         * header: {"alg":"ES256","kid":"AAECAw==","use":"ngc"}
         * payload: {"iat":1700000000,"nbf":1700000000,"exp":1700000600,
         *           "iss":"synthetic@example.invalid",
         *           "aud":"29d9ed98-a469-4536-ade2-f981bc1d605e","scope":"openid",
         *           "request_nonce":"synthetic-nonce",
         *           "deviceid":"00000000-0000-0000-0000-000000000001"}
         * </pre>
         *
         * <p>This documents the implementation, not confirmed service interoperability.
         * Alignment with the separate GetPRTWithNGC FIDO design remains unresolved; the example
         * does not establish service-mandated claims, encodings or lifetime requirements.
         */
        public static final String SIGNED_NATIVE_ASSERTION = "signed.native.assertion";

        /**
         * Original registered credential identifier, passed without re-encoding.
         */
        public static final String ORIGINAL_REGISTERED_CREDENTIAL_ID = "original.registered.credential.id";

        /**
         * broker request type.
         */
        public static final String ACCOUNT_REQUEST_TYPE = "broker.request.type";

        /**
         * PRT response header.
         */
        public static final String PRT_RESPONSE_HEADER = "x-ms-RefreshTokenCredential";

        /**
         * caller information UID.
         */
        public static final String CALLER_INFO_UID = "caller.info.uid";

        /**
         * String for caller package.
         */
        public static final String CALLER_INFO_PACKAGE = "caller.info.package";

        /**
         * String to return Broker DCF Auth Result.
         */
        public static final String BROKER_DCF_AUTH_RESULT = "broker_dcf_auth_result";

        /**
         * String to send Msal V2 Request params.
         */
        public static final String BROKER_REQUEST_V2 = "broker_request_v2";

        /**
         * String to send MSAL V2 Request params as gzip compressed byte array.
         */
        public static final String BROKER_REQUEST_V2_COMPRESSED = "broker_request_v2_compressed";

        /**
         * String to return Msal V2 response.
         */
        public static final String BROKER_RESULT_V2 = "broker_result_v2";

        /**
         * String to return MSA: V2 response as gzip compressed byte array.
         */
        public static final String BROKER_RESULT_V2_COMPRESSED = "broker_result_v2_compressed";

        /**
         * Represents the broker device mode boolean (true = shared device mode).
         * This is used to determine what PublicClientApplication MSAL will return to its caller.
         */
        public static final String BROKER_DEVICE_MODE = "broker_device_mode";

        /**
         * String for generate shr result.
         */
        public static final String BROKER_GENERATE_SSO_TOKEN_RESULT = "broker_generate_sso_token";

        /**
         * String for all SSO tokens result.
         */
        public static final String BROKER_GENERATE_ALL_SSO_TOKENS_RESULT = "broker_generate_all_sso_tokens";

        /**
         * String for broker webapps get contracts result.
         */
        public static final String BROKER_WEBAPPS_GET_CONTRACTS_RESULT = "web_apps_contracts";

        /**
         * String for broker webapps request.
         */
        public static final String BROKER_WEB_APPS_EXECUTE_REQUEST = "web_apps_execute_request";

        /**
         * String for broker webapps additional required params.
         */
        public static final String BROKER_WEB_APPS_ADDITIONAL_REQUIRED_PARAMS = "additional_required_params";

        /**
         * String for broker webapps response.
         */
        public static final String BROKER_WEB_APPS_SUCCESSFUL_RESULT = "web_app_successful_result";

        /**
         * String for compressed broker webapps response.
         */
        public static final String BROKER_WEB_APPS_SUCCESSFUL_RESULT_COMPRESSED = "web_app_successful_result_compressed";

        /**
         * String for broker webapps interactive intent.
         */
        public static final String BROKER_WEB_APPS_INTERACTIVE_INTENT = "web_apps_interactive_intent";

        /**
         * String for broker webapps error result.
         */
        public static final String BROKER_WEB_APPS_ERROR_RESULT = "web_apps_error_result";

        /**
         * String for generate shr result.
         */
        public static final String BROKER_GENERATE_SHR_RESULT = "broker_generate_shr_result";

        /**
         * String for the preferred auth method code.
         */
        public static final String PREFERRED_AUTH_METHOD_CODE = "preferred_auth_method_CODE";

        /**
         * String to return a true if the request succeeded, false otherwise.
         */
        public static final String BROKER_REQUEST_V2_SUCCESS = "broker_request_v2_success";

        /**
         * String to send true if the request should send the PkeyAuth header to the token endpoint, false otherwise.
         */
        public static final String SHOULD_SEND_PKEYAUTH_HEADER_TO_THE_TOKEN_ENDPOINT = "should.send.pkeyauth.header";

        /**
         * String for ssl prefix.
         */
        public static final String REDIRECT_SSL_PREFIX = "https://";

        /**
         * WebView routing value when the target URL from a target=_blank navigation is null.
         */
        public static final String WEBVIEW_TARGET_BLANK_ROUTE_NULL_URL = "null_url";

        /**
         * WebView routing value when the target URL is not SSL-protected.
         */
        public static final String WEBVIEW_TARGET_BLANK_ROUTE_NON_SSL = "non_ssl";

        /**
         * WebView routing value when an OpenID VC target is delegated to the authentication WebView.
         */
        public static final String WEBVIEW_TARGET_BLANK_ROUTE_OPENID_VC = "openid_vc";

        /**
         * WebView routing value when the target URL is delegated to the system browser.
         */
        public static final String WEBVIEW_TARGET_BLANK_ROUTE_BROWSER = "browser";

        /**
         * HTTPS popup loaded inline after external browser dispatch failed.
         */
        public static final String WEBVIEW_TARGET_BLANK_ROUTE_BROWSER_FALLBACK = "browser_fallback";

        /**
         * WebView routing value when the popup was not initiated by a user gesture.
         */
        public static final String WEBVIEW_TARGET_BLANK_ROUTE_NO_USER_GESTURE = "no_user_gesture";

        /**
         * Prefix in the redirect for PlayStore.
         */
        public static final String PLAY_STORE_INSTALL_PREFIX = "market://details?id=";

        /**
         * Another prefix in the redirect for PlayStore.
         */
        public static final String PLAY_STORE_INSTALL_APP_PREFIX = "https://play.google.com/store/apps/details?id=";

        /**
         * String for expiration buffer.
         * Integer for token expiration buffer. see {@link AuthenticationSettings#mExpirationBuffer}
         */
        public static final String EXPIRATION_BUFFER = "expiration.buffer";

        /**
         * String for authorization scope.
         */
        public static final String AUTH_SCOPE = "scope";

        /**
         * String for authorization state.
         */
        public static final String AUTH_STATE = "state";

        /**
         * String for authorization response type.
         */
        public static final String AUTH_RESPONSE_TYPE = "response_type";

        /**
         * String for library name.
         */
        public static final String LIB_NAME = "library_name";

        /**
         * String for library version.
         */
        public static final String LIB_VERSION = "library_version";

        /**
         * String for the package name of the client app.
         */
        public static final String CLIENT_APP_PACKAGE_NAME = "client_app_package_name";

        /**
         * String of account environment key.
         */
        public static final String ENVIRONMENT = "environment";

        /**
         * String to return account list from broker.
         */
        public static final String BROKER_ACCOUNTS = "broker_accounts";

        /**
         * String to return MSA account list from LTW broker.
         */
        public static final String RESTORED_BROKER_MSA_ACCOUNT_NAMES = "restored_broker_msa_account_names";

        /**
         * String to return account list as compressed json.
         */
        public static final String BROKER_ACCOUNTS_COMPRESSED = "broker_accounts_compressed";

        public static final String BROKER_KEYSTORE_SYMMETRIC_KEY = "broker_keystore_symmetric_key";

        /**
         * String indicating a broker flow that Authenticator should route to.
         * See BrokerAccountManagerOperation for more info.
         */
        public static final String BROKER_ACCOUNT_MANAGER_OPERATION_KEY = "com.microsoft.broker_accountmanager_operation_key";

        /**
         * Boolean to return when a broker account is successfully removed.
         */
        public static final String REMOVE_BROKER_ACCOUNT_SUCCEEDED = "remove_broker_account_succeeded";

        /**
         * Boolean to return when a Broker RT is successfully updated.
         */
        public static final String UPDATE_BROKER_RT_SUCCEEDED = "update_broker_rt_succeeded";

        /**
         * Boolean true only after native PSI response validation, key import and existing-account
         * save return successfully. Does not promise durable persistence or token acquisition.
         */
        public static final String NATIVE_PSI_PRT_RECOVERY_SUCCEEDED = "native_psi_prt_recovery_succeeded";

        /**
         * HELLO response Boolean indicating that the native PSI PRT recovery handler is implemented.
         * Clients require an exact true value in addition to the API's minimum protocol version.
         * This does not indicate account-specific credential or storage eligibility.
         * A stub or fail-closed placeholder must omit this key or return false.
         */
        public static final String NATIVE_PSI_PRT_RECOVERY_HANDLER_AVAILABLE = "native_psi_prt_recovery_handler_available";

        /**
         * Optional HELLO response String[] of case-sensitive JWS algorithms accepted by the native
         * PSI recovery handler under its current configuration: ES256, ES384 and/or RS256.
         * Requires the handler flag to be exactly true and the native API's protocol minimum.
         * Absence on an otherwise-valid legacy response means ES256 only. A present value must
         * be a nonempty, duplicate-free String[] of supported names; malformed values fail closed.
         * This is not registration algorithm negotiation or account/storage eligibility.
         * Callers must check their existing key's algorithm before nonce acquisition/authorization
         * and recheck the elected active broker and capability before dispatch, without rerouting.
         */
        public static final String NATIVE_PSI_PRT_RECOVERY_SUPPORTED_ALGORITHMS = "native_psi_prt_recovery_supported_algorithms";

        /**
         * Boolean to return when broker flights is successfully set.
         */
        public static final String SET_FLIGHTS_SUCCEEDED = "set_flights_succeeded";

        /**
         * All of the active flights.
         */
        public static final String GET_FLIGHTS_RESULT = "active_flights";

        /**
         * The Bundle key name of the result of the number match operation.
         */
        public static final String GET_NUMBER_MATCH_RESULT = "number_match";

        /**
         * SessionID for the number match operation.
         */
        public static final String SESSION_ID = "session_id";

        /**
         * Time out for the AccountManager's remove account operation in broker.
         */
        public static final int ACCOUNT_MANAGER_REMOVE_ACCOUNT_TIMEOUT_IN_MILLISECONDS = 5000;

        /**
         * The Bundle key name of serialized parameters for the PoP auth scheme.
         */
        public static final String AUTH_SCHEME_PARAMS_POP = "pop_parameters";

        /**
         * The Bundle key name of incidentId for powerlift incident.
         */
        public static final String POWERLIFT_INCIDENT_ID = "powerLiftincidentId";
        /**
         * The Bundle key name of powerliftApiKey for uploading powerlift incident.
         */
        public static final String POWERLIFT_API_KEY = "powerLiftApiKey";
        /**
         * The Bundle key name of tenantId  for uploading powerlift incident.
         */
        public static final String POWERLIFT_TENANT_ID = "powerLiftTenantId";

        /**
         * The scheme for the app link redirect URI used by the broker.
         */
        public static final String BROKER_APP_LINK_REDIRECT_URL_SCHEME = "https";

        /**
         * The host for the app link redirect URIs used by the broker.
         */
        public static final String BROKER_APP_LINK_REDIRECT_URL_HOST = "login.microsoftonline.com";

        /**
         * The path prefix for the app link redirect URIs used by the broker.
         */
        public static final String BROKER_APP_LINK_REDIRECT_URL_PATH_PREFIX = "androidbroker";

        /**
         * Bundle identifiers for x-ms-clitelem info.
         */
        public static final class CliTelemInfo {

            private static final String PREFIX = "cliteleminfo.";

            /**
             * Bundle id for server errors.
             */
            public static final String SERVER_ERROR = PREFIX + "server_error";

            /**
             * Bundle id for server suberrors.
             */
            public static final String SERVER_SUBERROR = PREFIX + "server_suberror";

            /**
             * Bundle id for refresh token age.
             */
            public static final String RT_AGE = PREFIX + "rt_age";

            /**
             * Bundle id for spe_ring info.
             */
            public static final String SPE_RING = PREFIX + "spe_ring";
        }
    }

    @NoArgsConstructor(access = AccessLevel.PRIVATE)
    public static final class OAuth2Scopes {

        /**
         * Scope to get get open id connect ID token
         */
        public static final String OPEN_ID_SCOPE = "openid";

        /**
         * Scope to give the app access to get resources on behalf of user for an extended time.
         * App can receive refresh tokens using this scope.
         */
        public static final String OFFLINE_ACCESS_SCOPE = "offline_access";

        /**
         * Scope to get user profile information as a part Id token
         */
        public static final String PROFILE_SCOPE = "profile";

        /**
         * Custom scope used to get PRT
         */
        public static final String AZA_SCOPE = "aza";

        /**
         * Scope to get email claim as part of the ID Token
         */
        public static final String EMAIL = "email";

        /**
         * Used in the interrupt flow. See BrokerJoinedAccountController for more info.
         * The BRT request made with this resourceID will contain the updated claim acquired in the interrupt flow performed before it.
         */
        public static final String CLAIMS_UPDATE_RESOURCE = "urn:aad:tb:update:prt/.default";
    }

    /**
     * Represents Broker operations that should be invoked by Authenticator.java (MSAL-Broker AccountManager flow).
     * See MicrosoftAuthServiceOperation for more info.
     */
    @NoArgsConstructor(access = AccessLevel.PRIVATE)
    public static final class BrokerAccountManagerOperation {

        public static final String HELLO = "HELLO";

        public static final String GET_ACCOUNTS = "GET_ACCOUNTS";

        public static final String ACQUIRE_TOKEN_SILENT = "ACQUIRE_TOKEN_SILENT";

        public static final String FETCH_DCF_AUTH_RESULT = "FETCH_DCF_AUTH_RESULT";

        public static final String ACQUIRE_TOKEN_DCF = "ACQUIRE_TOKEN_DCF";

        public static final String GET_INTENT_FOR_INTERACTIVE_REQUEST = "GET_INTENT_FOR_INTERACTIVE_REQUEST";

        public static final String REMOVE_ACCOUNT = "REMOVE_ACCOUNT";

        public static final String GET_DEVICE_MODE = "GET_DEVICE_MODE";

        public static final String GET_CURRENT_ACCOUNT = "GET_CURRENT_ACCOUNT";

        public static final String REMOVE_ACCOUNT_FROM_SHARED_DEVICE = "REMOVE_ACCOUNT_FROM_SHARED_DEVICE";

        public static final String GENERATE_SHR = "GENERATE_SHR";
    }

    @NoArgsConstructor(access = AccessLevel.PRIVATE)
    public static final class BrokerContentProvider {
        /**
         * URI Scheme constant to invoke content provider.
         */
        public static final String CONTENT_SCHEME = "content://";

        /**
         * URI Authority constant for content provider.
         * <p>
         * This is will be pre-fixed by com.azure.authenticator or com.microsoft.windowsintune.companyportal
         * depending on which ever is the active broker.
         */
        public static final String AUTHORITY = "microsoft.identity.broker";

        private static final String VERSION_1 = ONE_POINT_ZERO;
        private static final String VERSION_3 = THREE_POINT_ZERO;
        private static final String VERSION_6 = "6.0";
        private static final String VERSION_7 = "7.0";
        private static final String BROKER_VERSION_1 = ONE_POINT_ZERO;
        private static final String BROKER_VERSION_3 = THREE_POINT_ZERO;
        private static final String BROKER_VERSION_4 = FOUR_POINT_ZERO;
        private static final String BROKER_VERSION_5 = FIVE_POINT_ZERO;
        private static final String BROKER_VERSION_6 = "6.0";


        /**
         * Tie the API paths and codes into a single object structure to stop us from having to keep
         * them in sync.  This is designed to pull all the parts of the API definition into a single
         * place, so that we only need to make updates in one location, and it's clearer what we need
         * to do when adding new APIs.
         */
        @AllArgsConstructor
        public enum API {
            MSAL_HELLO(MSAL_HELLO_PATH, null, VERSION_3),
            ACQUIRE_TOKEN_INTERACTIVE(MSAL_ACQUIRE_TOKEN_INTERACTIVE_PATH, null, VERSION_3),
            ACQUIRE_TOKEN_SILENT(MSAL_ACQUIRE_TOKEN_SILENT_PATH, null, VERSION_3),
            GET_ACCOUNTS(MSAL_GET_ACCOUNTS_PATH, null, VERSION_3),
            REMOVE_ACCOUNT(MSAL_REMOVE_ACCOUNT_PATH, null, VERSION_3),
            GET_CURRENT_ACCOUNT_SHARED_DEVICE(MSAL_GET_CURRENT_ACCOUNT_SHARED_DEVICE_PATH, null, VERSION_3),
            GET_DEVICE_MODE(MSAL_GET_DEVICE_MODE_PATH, null, VERSION_3),
            SIGN_OUT_FROM_SHARED_DEVICE(MSAL_SIGN_OUT_FROM_SHARED_DEVICE_PATH, null, VERSION_3),
            GENERATE_SHR(GENERATE_SHR_PATH, null, VERSION_6),
            BROKER_HELLO(BROKER_API_HELLO_PATH, BROKER_VERSION_1, null),
            BROKER_GET_ACCOUNTS(BROKER_API_GET_BROKER_ACCOUNTS_PATH, BROKER_VERSION_1, null),
            BROKER_REMOVE_ACCOUNT(BROKER_API_REMOVE_BROKER_ACCOUNT_PATH, BROKER_VERSION_1, null),
            BROKER_UPDATE_BRT(BROKER_API_UPDATE_BRT_PATH, BROKER_VERSION_1, null),
            BROKER_SET_FLIGHTS(BROKER_API_SET_FLIGHTS_PATH, BROKER_VERSION_3, null),
            BROKER_GET_FLIGHTS(BROKER_API_GET_FLIGHTS_PATH, BROKER_VERSION_3, null),

            GET_SSO_TOKEN(GET_SSO_TOKEN_PATH, null, VERSION_7),
            GET_ALL_SSO_TOKENS(GET_ALL_SSO_TOKENS_PATH, null, null),

            UNKNOWN(null, null, null),
            DEVICE_REGISTRATION_PROTOCOLS(DEVICE_REGISTRATION_PROTOCOLS_PATH, null, null),
            BROKER_UPLOAD_LOGS(BROKER_API_UPLOAD_LOGS, BROKER_VERSION_4, null),
            FETCH_DCF_AUTH_RESULT(MSAL_FETCH_DCF_AUTH_RESULT_PATH, null, null),
            ACQUIRE_TOKEN_DCF(MSAL_ACQUIRE_TOKEN_DCF_PATH, null, null),
            BROKER_DISCOVERY_METADATA_RETRIEVAL(RETRIEVE_BROKER_DISCOVERY_METADATA_PATH, null, null),
            BROKER_DISCOVERY_FROM_SDK(BROKER_DISCOVERY_FROM_SDK_PATH, null, null),
            BROKER_DISCOVERY_SET_ACTIVE_BROKER(BROKER_DISCOVERY_SET_ACTIVE_BROKER_PATH, null, null),
            PASSTHROUGH(PASSTHROUGH_PATH, null, null),
            READ_RESTRICTIONS_MANAGER(READ_RESTRICTIONS_MANAGER_PATH, null, null),
            GET_PREFERRED_AUTH_METHOD(BrokerContentProvider.GET_PREFERRED_AUTH_METHOD, null, null),
            BROKER_INDIVIDUAL_LOGS_UPLOAD(BROKER_INDIVIDUAL_LOGS_UPLOAD_PATH, null, null),
            BROKER_RESTORE_MSA_ACCOUNTS_WITH_TRANSFER_TOKENS(BROKER_RESTORE_MSA_ACCOUNTS_WITH_TRANSFER_TOKENS_PATH, BROKER_VERSION_5, null),

            WEBAPPS_GET_SUPPORTED_WEB_APPS_CONTRACTS(WEBAPPS_GET_SUPPORTED_WEB_APPS_CONTRACTS_PATH, null, null),
            WEBAPPS_EXECUTE_WEB_APPS_REQUEST(WEBAPPS_EXECUTE_WEB_APPS_REQUEST_PATH, null, null),
            PROVISION_RESOURCE_ACCOUNT(PROVISION_RESOURCE_ACCOUNT_PATH, null, null),
            GET_AAD_DEVICE_ID(GET_AAD_DEVICE_ID_PATH, null, null),
            BROKER_GET_NUMBER_MATCH(BROKER_API_GET_NUMBER_MATCH_PATH, BROKER_VERSION_3, null),
            BROKER_RECOVER_PRT_WITH_NATIVE_PSI(BROKER_API_RECOVER_PRT_WITH_NATIVE_PSI_PATH, BROKER_VERSION_6, null);


            /**
             * The content provider path that the API exists behind.
             */
            private final String mPath;
            /**
             * The broker-host-to-broker protocol version that the API requires.
             */
            private final String mBrokerVersion;
            /**
             * The msal-to-broker version that the API requires.
             */
            private final String mMsalVersion;

            public String getPath(){
                return mPath;
            }

            public String getBrokerVersion(){
                return mBrokerVersion;
            }

            public String getMsalVersion(){
                return mMsalVersion;
            }
        }

        /**
         * URI Path constant for MSAL-to-Broker hello request using ContentProvider.
         */
        public static final String MSAL_HELLO_PATH = "/hello";

        /**
         * URI Path constant for MSAL-to-Broker acquireTokenInteractive request using ContentProvider.
         */
        public static final String MSAL_ACQUIRE_TOKEN_INTERACTIVE_PATH = "/acquireTokenInteractive";

        /**
         * URI Path constant for MSAL-to-Broker acquireTokenSilent request using ContentProvider.
         */
        public static final String MSAL_ACQUIRE_TOKEN_SILENT_PATH = "/acquireTokenSilent";

        /**
         * URI Path constant for MSAL-to-Broker fetchDCFAuthResult request using ContentProvider.
         */
        public static final String MSAL_FETCH_DCF_AUTH_RESULT_PATH = "/fetchDCFAuthResult";

        /**
         * URI Path constant for MSAL-to-Broker acquireTokenDCF request using ContentProvider.
         */
        public static final String MSAL_ACQUIRE_TOKEN_DCF_PATH = "/acquireTokenDCF";

        /**
         * URI Path constant for MSAL-to-Broker getAccounts request using ContentProvider.
         */
        public static final String MSAL_GET_ACCOUNTS_PATH = "/getAccounts";

        /**
         * URI Path constant for MSAL-to-Broker removeAccounts request using ContentProvider.
         */
        public static final String MSAL_REMOVE_ACCOUNT_PATH = "/removeAccounts";

        /**
         * URI Path constant for MSAL-to-Broker getCurrentAccountSharedDevice request using ContentProvider.
         */
        public static final String MSAL_GET_CURRENT_ACCOUNT_SHARED_DEVICE_PATH = "/getCurrentAccountSharedDevice";

        /**
         * URI Path constant for MSAL-to-Broker getDeviceMode request using ContentProvider.
         */
        public static final String MSAL_GET_DEVICE_MODE_PATH = "/getDeviceMode";

        /**
         * URI Path constant for MSAL-to-Broker signOutFromSharedDevice request using ContentProvider.
         */
        public static final String MSAL_SIGN_OUT_FROM_SHARED_DEVICE_PATH = "/signOutFromSharedDevice";

        /**
         * URI Path constant for MSAL-to-Broker generateShr request using ContentProvider.
         */
        public static final String GENERATE_SHR_PATH = "/generateShr";

        /**
         * URI Path constant for BrokerApi-to-Broker hello request using ContentProvider.
         */
        public static final String BROKER_API_HELLO_PATH = "/brokerApi/hello";

        public static final String BROKER_API_UPLOAD_LOGS = "/brokerApi/uploadBrokerLogs";

        /**
         * URI Path constant for BrokerApi-to-Broker getBrokerAccounts request using ContentProvider.
         */
        public static final String BROKER_API_GET_BROKER_ACCOUNTS_PATH = "/brokerApi/getBrokerAccounts";

        /**
         * URI Path constant for BrokerApi-to-Broker redeemMsaAccounts request using ContentProvider.
         */
        public static final String BROKER_RESTORE_MSA_ACCOUNTS_WITH_TRANSFER_TOKENS_PATH  = "/brokerApi/restoreMsaAccountsWithTransferTokens";

        /**
         * URI Path constant for BrokerApi-to-Broker removeBrokerAccount request using ContentProvider.
         */
        public static final String BROKER_API_REMOVE_BROKER_ACCOUNT_PATH = "/brokerApi/removeBrokerAccount";

        /**
         * URI Path constant for BrokerApi-to-Broker updateBrt request using ContentProvider.
         */
        public static final String BROKER_API_UPDATE_BRT_PATH = "/brokerApi/updateBrt";

        /**
         * Normal Broker API path for recovering an existing account's PRT using native PSI proof.
         */
        public static final String BROKER_API_RECOVER_PRT_WITH_NATIVE_PSI_PATH = "/brokerApi/recoverPrtWithNativePsi";

        /**
         * Broker api path constant for setting flight information.
         */
        public static final String BROKER_API_SET_FLIGHTS_PATH = "/brokerApi/setFlights";

        /**
         * Broker api path constant for adding flight information.
         */
        public static final String BROKER_API_GET_FLIGHTS_PATH = "/brokerApi/getFlights";

        /**
         * Broker api path constant for getting number match.
         */
        public static final String BROKER_API_GET_NUMBER_MATCH_PATH = "/brokerApi/getNumberMatch";

        /**
         * ContentProvider path for retrieving Broker Discovery Metadata.
         */
        public static final String RETRIEVE_BROKER_DISCOVERY_METADATA_PATH = "/brokerElection/brokerDiscoveryMetadataRetrieval";

        /**
         * ContentProvider path for triggering Broker Discovery on Broker side.
         */
        public static final String BROKER_DISCOVERY_FROM_SDK_PATH = "/brokerElection/brokerDiscoveryFromSdk";

        /**
         * ContentProvider path for setting active Broker.
         * Can only be invoked by known broker apps only.
         */
        public static final String BROKER_DISCOVERY_SET_ACTIVE_BROKER_PATH = "/brokerElection/setActiveBroker";

        /**
         * Broker api path for passthrough communication betwwen brokers.
         */
        public static final String PASSTHROUGH_PATH = "/passthrough";

        /**
         * Api path for uploading broker logs from the invoked app.
         */
        public static final String BROKER_INDIVIDUAL_LOGS_UPLOAD_PATH = "/brokerIndividualLogsUpload";

        /**
         * Broker api path constant for adding flight information.
         */
        public static final String GET_SSO_TOKEN_PATH = "/ssoToken";

        /**
         * Api path for getting all SSO tokens based on environment.
         */
        public static final String GET_ALL_SSO_TOKENS_PATH = "/allSsoTokens";

        /**
         * ContentProvider path to get the preferred auth method.
         */
        public static final String GET_PREFERRED_AUTH_METHOD = "/getPreferredAuthMethod";

        /**
         * ContentProvider path to read the restrictions manager.
         */
        public static final String READ_RESTRICTIONS_MANAGER_PATH = "/readRestrictionsManager";

        /**
         * Broker api path constant for execute device registration protocols.
         * Note: The path was updated because in release 9.0.1 a part of the NEW WPJ API was exposed
         * but the WpjController used in this release is still the legacy controller, which can
         * produce errors if an app using the NEW WPJ API communicates with this version of the broker.
         */
        public static final String DEVICE_REGISTRATION_PROTOCOLS_PATH = "/multipledeviceRegistration/protocols";

        /**
         * Broker ContentProvider path for getting Web App supported contracts.
         */
        public static final String WEBAPPS_GET_SUPPORTED_WEB_APPS_CONTRACTS_PATH = "/webapp/getSupportedWebAppsContracts";

        /**
         * Broker ContentProvider path for executing Web App request.
         */
        public static final String WEBAPPS_EXECUTE_WEB_APPS_REQUEST_PATH = "/webapp/executeWebAppsRequest";


        public static final String PROVISION_RESOURCE_ACCOUNT_PATH = "/provisionResourceAccount";

        public static final String GET_AAD_DEVICE_ID_PATH = "/getAadDeviceId";

        /**
         * BrokerContentProvider URI code constant for MSAL-to-Broker hello request.
         */
        public static final int MSAL_HELLO_URI_CODE = 1;

        /**
         * BrokerContentProvider URI code constant for MSAL-to-Broker acquireTokenInteractive request.
         */
        public static final int MSAL_ACQUIRE_TOKEN_INTERACTIVE_CODE = 2;

        /**
         * BrokerContentProvider URI code constant for MSAL-to-Broker acquireTokenSilent request.
         */
        public static final int MSAL_ACQUIRE_TOKEN_SILENT_CODE = 3;

        /**
         * BrokerContentProvider URI code constant for MSAL-to-Broker getAccounts request.
         */
        public static final int MSAL_GET_ACCOUNTS_CODE = 4;

        /**
         * BrokerContentProvider URI code constant for MSAL-to-Broker removeAccounts request.
         */
        public static final int MSAL_REMOVE_ACCOUNTS_CODE = 5;

        /**
         * BrokerContentProvider URI code constant for MSAL-to-Broker getCurrentAccountSharedDevice request.
         */
        public static final int MSAL_GET_CURRENT_ACCOUNT_SHARED_DEVICE_CODE = 6;

        /**
         * BrokerContentProvider URI code constant for MSAL-to-Broker getDeviceMode request.
         */
        public static final int MSAL_GET_DEVICE_MODE_CODE = 7;

        /**
         * BrokerContentProvider URI code constant for MSAL-to-Broker signOutFromSharedDevice request.
         */
        public static final int MSAL_SIGN_OUT_FROM_SHARED_DEVICE_CODE = 8;

        /**
         * BrokerContentProvider URI code constant for BrokerApi-to-Broker signOutFromSharedDevice request.
         */
        public static final int BROKER_API_HELLO_URI_CODE = 9;

        /**
         * BrokerContentProvider URI code constant for BrokerApi-to-Broker getBrokerAccounts request.
         */
        public static final int BROKER_API_GET_BROKER_ACCOUNTS_CODE = 10;

        /**
         * BrokerContentProvider URI code constant for BrokerApi-to-Broker removeBrokerAccount request.
         */
        public static final int BROKER_API_REMOVE_BROKER_ACCOUNT_CODE = 11;

        /**
         * BrokerContentProvider URI code constant for BrokerApi-to-Broker updateBrt request.
         */
        public static final int BROKER_API_UPDATE_BRT_CODE = 12;

        /**
         * BrokerContentProvider URI code constant for MSAL-to-Broker generateSHR request.
         */
        public static final int MSAL_GENERATE_SHR_CODE = 13;

    }

    public static final class CompanyPortalContentProviderCall {

        /**
         * Intune CompanyPortal's ContentProvider String Authority constant for Clearing App policies.
         */
        public static final String COMPANY_PORTAL_CONTENT_PROVIDER_AUTHORITY =
                "content://com.microsoft.intune.omadm.authenticator";

        /**
         * Intune CompanyPortal's ContentProvider method constant for Clearing App policies.
         */
        public static final String COMPANY_PORTAL_CONTENT_PROVIDER_METHOD_ON_GLOBAL_SIGNOUT =
                "onGlobalSignOut";

    }

    public static final class IntuneContentProviderCall {

        /**
         * Intune's ContentProvider URI code constant for AppDataClearAction request.
         */
        public static final String AUTHORITY =
                "content://com.microsoft.intune.shareduserlessdataclear/datacollection";

        /**
         * A functional mapping in Intune's ContentProvider result Bundle for AppDataClearAction.
         */
        public static final String IS_APP_DATA_CLEAR_ACTION = "AppDataClearResult";

        /**
         * A functional mapping in Intune's ContentProvider result Bundle for Pending Intent.
         */
        public static final String INTUNE_PENDING_INTENT = "AppDataClearIntent";

        /**
         * String value indicating unsupported AppDataClearAction.
         */
        public static final String APP_DATA_CLEAR_UNSUPPORTED = "UNSUPPORTED";

        /**
         * String value indicating supported AppDataClearAction.
         */
        public static final String APP_DATA_CLEAR_SUPPORTED = "SUPPORTED";

    }

    public static final class LtwContentProviderCall {

        /**
         * LTW's ContentProvider String Authority constant for getting if it is pre-installed.
         */
        public static final String LTW_CONTENT_PROVIDER_AUTHORITY =
                "content://com.microsoft.appmanager.accountstateprovider";

        /**
         * LTW's ContentProvider method constant for getting if it is pre-installed.
         */
        public static final String LTW_CONTENT_PROVIDER_METHOD_IS_PRE_INSTALL_LTW =
                "isPreinstallLTW";

    }

    public static final class AuthorizationIntentKey {

        public static final String AUTH_INTENT = "com.microsoft.identity.auth.intent";

        public static final String REQUEST_URL = "com.microsoft.identity.request.url";

        public static final String REDIRECT_URI = "com.microsoft.identity.request.redirect.uri";

        public static final String REQUEST_HEADERS = "com.microsoft.identity.request.headers";

        public static final String POST_PAGE_LOADED_URL = "com.microsoft.identity.post.page.loaded.url";

        public static final String AUTHORIZATION_AGENT = "com.microsoft.identity.client.authorization.agent";

        public static final String REQUEST_ID = "com.microsoft.identity.request.id";

        public static final String AUTHORIZATION_FINAL_URL = "com.microsoft.identity.client.final.url";

        public static final String WEB_VIEW_ZOOM_CONTROLS_ENABLED = "com.microsoft.identity.web.view.zoom.controls.enabled";

        public static final String WEB_VIEW_ZOOM_ENABLED = "com.microsoft.identity.web.view.zoom.enabled";

        public static final String WEB_VIEW_WEB_CP_ENABLED = "com.microsoft.identity.web.view.web.cp.enabled";

        /**
         * Suppresses process-local onboarding recorder lookup for this invocation.
         * Absence preserves the existing lookup behavior.
         */
        public static final String SKIP_ONBOARDING_RECORDER_LOOKUP =
                "com.microsoft.identity.skip.onboarding.recorder.lookup";

        public static final String MAM_CA_INSTALL_REFERRER_ENABLED = "com.microsoft.identity.mam.ca.install.referrer.enabled";

        public static final String OTEL_CONTEXT_CARRIER = "otel_context_carrier";

        public static final String WEB_VIEW_SILENT_AUTHORIZATION_FLOW_TIMEOUT = "com.microsoft.identity.web.view.silent.authorization.flow.timeout";
    }

    public static final class AuthorizationIntentAction {
        /**
         * An intent action specifying that the authorization result redirect was returned to the application.
         */
        public static final String REDIRECT_RETURNED_ACTION = "redirect_returned_action";

        /**
         * An intent action specifying that the activity receiving the authorization result redirect should be destroyed.
         */
        public static final String DESTROY_REDIRECT_RECEIVING_ACTIVITY_ACTION = "destroy_redirect_receiving_activity_action";

        /**
         * An intent action used to tell the activity used to launch custom tabs that it should re-launch in order to close the custom tabs UI
         * Custom Tabs does not provide a mechanism to programmtically close custom tabs... hence we have to make this happen via the activity used
         * to launch custom tabs and intent flags to clear the task.
         */
        public static final String REFRESH_TO_CLOSE = "refresh_to_close";
    }

    public static final class TelemetryEvents {
        public static final String DECRYPTION_ERROR = "decryption_error_v2";

        // The event names have been wrong. It should be keystore, not keychain.
        public static final String KEYSTORE_WRITE_START = "keychain_write_v2_start";
        public static final String KEYSTORE_WRITE_END = "keychain_write_v2_end";
        public static final String KEYSTORE_READ_START = "keychain_read_v2_start";
        public static final String KEYSTORE_READ_END = "keychain_read_v2_end";

        public static final String KEY_RETRIEVAL_START = "key_retrieval_v2_start";

        public static final String KEY_RETRIEVAL_END = "key_retrieval_v2_end";

        public static final String KEY_DISTRIBUTION_START = "key_distribution_v2_start";

        public static final String KEY_DISTRIBUTION_END = "key_distribution_v2_end";

        public static final String KEY_CREATED = "key_created_v2";

        public static final String SHARED_DEVICE_REGISTERED = "shared_device_registered";

        public static final String USER_SIGNED_INTO_SHARED_DEVICE = "user_signed_into_shared_device";

        public static final String USER_SIGNED_OUT_FROM_SHARED_DEVICE = "user_signed_out_from_shared_device";
    }

    /**
     * Sdk platform and Sdk version fields.
     */
    public static final class SdkPlatformFields {
        /**
         * The String representing the sdk platform.
         */
        public static final String PRODUCT = "x-client-SKU";

        /**
         * The String representing the sdk version.
         */
        @Deprecated
        public static final String VERSION = com.microsoft.identity.common.java.AuthenticationConstants.SdkPlatformFields.VERSION;
    }
}
