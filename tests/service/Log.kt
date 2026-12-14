// SPDX-License-Identifier: Apache-2.0
package android.util
object Log {fun e(tag:String,s:String,t:Throwable){throw AssertionError(s,t)}}
