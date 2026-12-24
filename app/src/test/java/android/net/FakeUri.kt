package android.net

import android.os.Parcel
import java.net.URI

/** android.net.Uri is a stub in JVM tests: this one answers from java.net.URI. In this package because Uri's constructor is. */
class FakeUri(private val text: String) : Uri() {
    private val uri = URI(text)
    override fun toString(): String = text
    override fun getScheme(): String? = uri.scheme
    override fun getHost(): String? = uri.host
    override fun getPort(): Int = uri.port
    override fun getPath(): String? = uri.path
    override fun getQuery(): String? = uri.query
    override fun getEncodedPath(): String? = uri.rawPath
    override fun getEncodedQuery(): String? = uri.rawQuery
    override fun getAuthority(): String? = uri.authority
    override fun getEncodedAuthority(): String? = uri.rawAuthority
    override fun getUserInfo(): String? = uri.userInfo
    override fun getEncodedUserInfo(): String? = uri.rawUserInfo
    override fun getFragment(): String? = uri.fragment
    override fun getEncodedFragment(): String? = uri.rawFragment
    override fun getSchemeSpecificPart(): String? = uri.schemeSpecificPart
    override fun getEncodedSchemeSpecificPart(): String? = uri.rawSchemeSpecificPart
    override fun getPathSegments(): List<String> = uri.path.orEmpty().split('/').filter { it.isNotEmpty() }
    override fun getLastPathSegment(): String? = pathSegments.lastOrNull()
    override fun isHierarchical(): Boolean = true
    override fun isRelative(): Boolean = uri.scheme == null
    override fun buildUpon(): Builder = throw UnsupportedOperationException()
    override fun describeContents(): Int = 0
    override fun writeToParcel(dest: Parcel, flags: Int) = Unit
}
