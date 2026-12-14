// Copyright (c) Microsoft Corporation. All rights reserved.
//
// Permission is hereby granted, free of charge, to any person obtaining a copy
// of this software and associated documentation files (the "Software"), to deal
// in the Software without restriction, including without limitation the rights
// to use, copy, modify, merge, publish, distribute, sublicense, and/or sell
// copies of the Software, and to permit persons to whom the Software is
// furnished to do so, subject to the following conditions:
//
// The above copyright notice and this permission notice shall be included in all
// copies or substantial portions of the Software.
//
// THE SOFTWARE IS PROVIDED "AS IS", WITHOUT WARRANTY OF ANY KIND, EXPRESS OR
// IMPLIED, INCLUDING BUT NOT LIMITED TO THE WARRANTIES OF MERCHANTABILITY,
// FITNESS FOR A PARTICULAR PURPOSE AND NONINFRINGEMENT. IN NO EVENT SHALL THE
// AUTHORS OR COPYRIGHT HOLDERS BE LIABLE FOR ANY CLAIM, DAMAGES OR OTHER
// LIABILITY, WHETHER IN AN ACTION OF CONTRACT, TORT OR OTHERWISE, ARISING FROM,
// OUT OF OR IN CONNECTION WITH THE SOFTWARE OR THE USE OR OTHER DEALINGS IN THE
// SOFTWARE.

package com.microsoft.identity.learning

import com.google.gson.JsonObject

internal const val PREVIEW_LABEL = "learning-live-preview"
internal const val PUBLISH_TEST_LABEL = "learning-publish-test"

private fun JsonObject.child(name: String): JsonObject =
    get(name)?.obj() ?: throw LearningFailure("Missing preview event field: $name")

internal fun authorizePreview(
    policy: Policy,
    approvedSha: String,
    eventText: String,
    approvedPublishSha: String = "",
    publishing: Boolean = false
): Boolean {
    val event = Json.parse(eventText).obj()
    val label = event.child("label").text("name")
    ensure(event.text("action") == "labeled" && label in setOf(PREVIEW_LABEL, PUBLISH_TEST_LABEL),
        "A live PR run requires an explicit learning-label event")
    val publicationTest = label == PUBLISH_TEST_LABEL
    ensure(!publishing || publicationTest, "Read-only preview events cannot publish")
    ensure(event.child("repository").text("full_name") == policy.repository, "Preview event repository mismatch")
    val sender = event.child("sender")
    val actor = Actor(sender.number("id"), sender.text("type"))
    ensure(actor.type == "User" && actor.id > 0 && actor.id !in policy.automationIds,
        "Only a non-automated human actor can request live preview")
    val pull = event.child("pull_request")
    ensure(pull.number("number") > 0 && pull.text("state") == "open", "Live PR runs require an open PR")
    val head = pull.child("head")
    val base = pull.child("base")
    ensure(head.child("repo").text("full_name") == policy.repository &&
        base.child("repo").text("full_name") == policy.repository && base.text("ref") == policy.base,
        "Live preview requires a same-repository PR targeting the approved base")
    val revision = if (publicationTest) approvedPublishSha else approvedSha
    ensure(sha(revision) && head.text("sha") == revision,
        "PR revision is not the explicitly approved commit for this run type")
    return publicationTest
}
