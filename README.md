# Microsoft Authentication Library Common for Android
[![Build Status](https://travis-ci.com/AzureAD/microsoft-authentication-library-common-for-android.svg?token=h2nbumGCE3DdxpFdJZ6S&branch=dev)](https://travis-ci.com/AzureAD/microsoft-authentication-library-common-for-android)

This library contains code shared between the [Active Directory Authentication Library (ADAL) for Android](https://github.com/AzureAD/azure-activedirectory-library-for-android) and the [Microsoft Authentication Library (MSAL) for Android](https://github.com/AzureAD/microsoft-authentication-library-for-android).  This library includes only internal classes and is **NOT** part of the public API.  The contents of this library are subject to change without notice.

### Issues
We encourage users of ADAL and MSAL to file issues against the library that they are using rather than against common.  This helps us understand the version of the common library in use based on the version of ADAL or MSAL against which you report the issue.  With that said, if you determine that the issue is indeed with common please go ahead and create it within this repo.  Likewise if you have a suggestion, request and/or other feedback relative to common please file it here.

### Contributing

For agent guidance, prerequisites, and repeatable build/test verification, see
[AGENTS.md](AGENTS.md). It links the existing domain instructions and CI workflows
and covers JVM, Android, instrumented, and consumer test layers.

Direct `android.util.Log` emissions are checked by `DirectAndroidLog` in the
Common, testutils, and UI automation lint tasks, including test sources.
`common:lintLocalDebug` also runs the other two modules' debug lint tasks when
they are included in the build. Document any necessary Logcat sink exemption at
the suppression site. Existing flight-off
branches retain their direct calls until `UseCommonLogger` is retired. Run the
detector's independent tests with `.\gradlew.bat -p .\tooling\direct-log-lint test`
on Windows, or `./gradlew -p ./tooling/direct-log-lint test` on macOS/Linux.
`UseCommonLogger` defaults to off; app processes without an initialized Common
flight manager continue using the legacy path.

This project welcomes contributions and suggestions.  Most contributions require you to agree to a
Contributor License Agreement (CLA) declaring that you have the right to, and actually do, grant us
the rights to use your contribution. For details, visit https://cla.microsoft.com.

When you submit a pull request, a CLA-bot will automatically determine whether you need to provide
a CLA and decorate the PR appropriately (e.g., label, comment). Simply follow the instructions
provided by the bot. You will only need to do this once across all repos using our CLA.

This project has adopted the [Microsoft Open Source Code of Conduct](https://opensource.microsoft.com/codeofconduct/).
For more information see the [Code of Conduct FAQ](https://opensource.microsoft.com/codeofconduct/faq/) or
contact [opencode@microsoft.com](mailto:opencode@microsoft.com) with any additional questions or comments.

### Android Studio Build Requirement
Please note that this project uses [Lombok](https://projectlombok.org/) internally and while using Android Studio you will need to install [Lombok Plugin](https://plugins.jetbrains.com/plugin/6317-lombok) to get the project to build successfully within Android Studio.
