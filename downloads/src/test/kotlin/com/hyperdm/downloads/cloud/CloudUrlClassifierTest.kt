package com.hyperdm.downloads.cloud

import com.google.common.truth.Truth.assertThat
import org.junit.Test

class CloudUrlClassifierTest {

    private fun cloud(rawUrl: String): CloudLink {
        val result = CloudUrlClassifier.classify(rawUrl)
        assertThat(result).isInstanceOf(CloudUrlClassification.Cloud::class.java)
        return (result as CloudUrlClassification.Cloud).link
    }

    private fun unsupported(rawUrl: String): CloudUrlClassification.Unsupported {
        val result = CloudUrlClassifier.classify(rawUrl)
        assertThat(result).isInstanceOf(CloudUrlClassification.Unsupported::class.java)
        return result as CloudUrlClassification.Unsupported
    }

    // region Google Drive

    @Test
    fun `drive file and folder paths classify with ids and provenance`() {
        val file = cloud("https://drive.google.com/file/d/1AbC_dEf-Gh/view?usp=sharing")
        assertThat(file.provider).isEqualTo(CloudProvider.GOOGLE_DRIVE)
        assertThat(file.form).isEqualTo(CloudLinkForm.GOOGLE_DRIVE_FILE_PATH)
        assertThat(file.resourceId).isEqualTo("1AbC_dEf-Gh")
        assertThat(file.resourceKind).isEqualTo(CloudResourceKind.FILE)
        assertThat(file.shareKey).isNull()
        assertThat(file.normalizedUrl).isEqualTo("https://drive.google.com/file/d/1AbC_dEf-Gh/view")

        val shortFile = cloud("https://drive.google.com/file/d/1AbC_dEf-Gh")
        assertThat(shortFile.form).isEqualTo(CloudLinkForm.GOOGLE_DRIVE_FILE_PATH)
        assertThat(shortFile.normalizedUrl).isEqualTo("https://drive.google.com/file/d/1AbC_dEf-Gh")

        val userFile = cloud("https://drive.google.com/file/u/0/d/1AbC_dEf-Gh/view")
        assertThat(userFile.resourceId).isEqualTo("1AbC_dEf-Gh")
        assertThat(userFile.resourceKind).isEqualTo(CloudResourceKind.FILE)

        val folder = cloud("https://drive.google.com/drive/folders/0AbC_Folder?usp=drive_link")
        assertThat(folder.form).isEqualTo(CloudLinkForm.GOOGLE_DRIVE_FOLDER_PATH)
        assertThat(folder.resourceId).isEqualTo("0AbC_Folder")
        assertThat(folder.resourceKind).isEqualTo(CloudResourceKind.FOLDER)
        assertThat(folder.normalizedUrl).isEqualTo("https://drive.google.com/drive/folders/0AbC_Folder")

        val userFolder = cloud("https://drive.google.com/drive/u/0/folders/0AbC_Folder")
        assertThat(userFolder.resourceKind).isEqualTo(CloudResourceKind.FOLDER)
        assertThat(userFolder.resourceId).isEqualTo("0AbC_Folder")

        val mobileFolder = cloud("https://drive.google.com/drive/mobile/folders/0AbC_Folder")
        assertThat(mobileFolder.resourceKind).isEqualTo(CloudResourceKind.FOLDER)
    }

    @Test
    fun `drive open and uc links are ambiguous forms with tracking stripped`() {
        val open = cloud("https://drive.google.com/open?id=0AbC_Open&usp=sharing&authuser=0")
        assertThat(open.form).isEqualTo(CloudLinkForm.GOOGLE_DRIVE_OPEN_QUERY)
        assertThat(open.resourceId).isEqualTo("0AbC_Open")
        // Drive does not encode file vs folder in /open?id=; resolvers probe metadata.
        assertThat(open.resourceKind).isNull()
        assertThat(open.normalizedUrl).isEqualTo("https://drive.google.com/open?id=0AbC_Open")

        val uc = cloud("https://drive.google.com/uc?id=0AbC_Uc&export=download&usp=sharing")
        assertThat(uc.form).isEqualTo(CloudLinkForm.GOOGLE_DRIVE_UC_DOWNLOAD)
        assertThat(uc.resourceId).isEqualTo("0AbC_Uc")
        assertThat(uc.resourceKind).isEqualTo(CloudResourceKind.FILE)
        assertThat(uc.normalizedUrl).isEqualTo("https://drive.google.com/uc?id=0AbC_Uc&export=download")

        val userContent = cloud("https://drive.usercontent.google.com/download?id=0AbC_User&export=download&authuser=0")
        assertThat(userContent.form).isEqualTo(CloudLinkForm.GOOGLE_DRIVE_USERCONTENT_DOWNLOAD)
        assertThat(userContent.resourceId).isEqualTo("0AbC_User")
        assertThat(userContent.resourceKind).isEqualTo(CloudResourceKind.FILE)
        assertThat(userContent.normalizedUrl)
            .isEqualTo("https://drive.usercontent.google.com/download?id=0AbC_User&export=download")
    }

    @Test
    fun `drive resourcekey is captured as a share key and kept out of the normalized url`() {
        val file = cloud("https://drive.google.com/file/d/0AbC_Key/view?resourcekey=0-SECRET_RESOURCE_KEY")
        assertThat(file.shareKey).isEqualTo("0-SECRET_RESOURCE_KEY")
        assertThat(file.normalizedUrl).isEqualTo("https://drive.google.com/file/d/0AbC_Key/view")
        assertThat(file.normalizedUrl).doesNotContain("SECRET")

        val open = cloud("https://drive.google.com/open?id=0AbC_Key&resourcekey=0-SECRET_RESOURCE_KEY")
        assertThat(open.shareKey).isEqualTo("0-SECRET_RESOURCE_KEY")
        assertThat(open.normalizedUrl).isEqualTo("https://drive.google.com/open?id=0AbC_Key")

        val malformedKey = cloud("https://drive.google.com/file/d/0AbC_Key/view?resourcekey=not%20valid")
        assertThat(malformedKey.shareKey).isNull()
    }

    @Test
    fun `drive urls missing an id or on unsupported drive pages are rejected with a reason`() {
        val missingFolderId = unsupported("https://drive.google.com/drive/folders/")
        assertThat(missingFolderId.provider).isEqualTo(CloudProvider.GOOGLE_DRIVE)
        assertThat(missingFolderId.reason).isEqualTo(CloudUnsupportedReason.MISSING_RESOURCE_ID)

        val missingFileId = unsupported("https://drive.google.com/file/u/0/d/")
        assertThat(missingFileId.reason).isEqualTo(CloudUnsupportedReason.MISSING_RESOURCE_ID)

        val missingOpenId = unsupported("https://drive.google.com/open?usp=sharing")
        assertThat(missingOpenId.reason).isEqualTo(CloudUnsupportedReason.MISSING_RESOURCE_ID)

        val missingUcId = unsupported("https://drive.google.com/uc?export=download")
        assertThat(missingUcId.reason).isEqualTo(CloudUnsupportedReason.MISSING_RESOURCE_ID)

        val badId = unsupported("https://drive.google.com/open?id=has%20space")
        assertThat(badId.reason).isEqualTo(CloudUnsupportedReason.MISSING_RESOURCE_ID)

        val missingUserContentId = unsupported("https://drive.usercontent.google.com/download")
        assertThat(missingUserContentId.provider).isEqualTo(CloudProvider.GOOGLE_DRIVE)
        assertThat(missingUserContentId.reason).isEqualTo(CloudUnsupportedReason.MISSING_RESOURCE_ID)
        assertThat(missingUserContentId.host).isEqualTo("drive.usercontent.google.com")

        val driveRoot = unsupported("https://drive.google.com/")
        assertThat(driveRoot.reason).isEqualTo(CloudUnsupportedReason.UNRECOGNIZED_PATH)

        val docsPage = unsupported("https://docs.google.com/document/d/0AbC_Doc/edit")
        assertThat(docsPage.provider).isEqualTo(CloudProvider.GOOGLE_DRIVE)
        assertThat(docsPage.reason).isEqualTo(CloudUnsupportedReason.UNRECOGNIZED_PATH)

        val userContentOther = unsupported("https://drive.usercontent.google.com/other")
        assertThat(userContentOther.reason).isEqualTo(CloudUnsupportedReason.UNRECOGNIZED_PATH)
    }

    // endregion

    // region Dropbox

    @Test
    fun `dropbox scl and shared links classify and keep rlkey out of the normalized url`() {
        val sclFile = cloud("https://www.dropbox.com/scl/fi/abc123/My%20File.pdf?rlkey=SECRET_RLKEY&dl=0&st=xyz&utm_source=x")
        assertThat(sclFile.provider).isEqualTo(CloudProvider.DROPBOX)
        assertThat(sclFile.form).isEqualTo(CloudLinkForm.DROPBOX_SCL_FILE)
        assertThat(sclFile.resourceId).isEqualTo("abc123")
        assertThat(sclFile.resourceKind).isEqualTo(CloudResourceKind.FILE)
        assertThat(sclFile.shareKey).isEqualTo("SECRET_RLKEY")
        assertThat(sclFile.normalizedUrl).isEqualTo("https://www.dropbox.com/scl/fi/abc123/My%20File.pdf?dl=0")
        assertThat(sclFile.normalizedUrl).doesNotContain("SECRET")

        val sclFolder = cloud("https://www.dropbox.com/scl/fo/folder123/Shared%20Folder?rlkey=SECRET_RLKEY&dl=0")
        assertThat(sclFolder.form).isEqualTo(CloudLinkForm.DROPBOX_SCL_FOLDER)
        assertThat(sclFolder.resourceId).isEqualTo("folder123")
        assertThat(sclFolder.resourceKind).isEqualTo(CloudResourceKind.FOLDER)
        assertThat(sclFolder.shareKey).isEqualTo("SECRET_RLKEY")
        assertThat(sclFolder.normalizedUrl).isEqualTo("https://www.dropbox.com/scl/fo/folder123/Shared%20Folder?dl=0")

        val sharedFile = cloud("https://www.dropbox.com/s/abc123/file.mp4?dl=1&utm_medium=copy_link")
        assertThat(sharedFile.form).isEqualTo(CloudLinkForm.DROPBOX_SHARED_FILE)
        assertThat(sharedFile.resourceId).isEqualTo("abc123")
        assertThat(sharedFile.resourceKind).isEqualTo(CloudResourceKind.FILE)
        assertThat(sharedFile.shareKey).isNull()
        assertThat(sharedFile.normalizedUrl).isEqualTo("https://www.dropbox.com/s/abc123/file.mp4?dl=1")

        val sharedFolder = cloud("https://www.dropbox.com/sh/folder123/AAA?dl=0&preview=logo.png")
        assertThat(sharedFolder.form).isEqualTo(CloudLinkForm.DROPBOX_SHARED_FOLDER)
        assertThat(sharedFolder.resourceId).isEqualTo("folder123")
        assertThat(sharedFolder.resourceKind).isEqualTo(CloudResourceKind.FOLDER)
        assertThat(sharedFolder.normalizedUrl)
            .isEqualTo("https://www.dropbox.com/sh/folder123/AAA?dl=0&preview=logo.png")
    }

    @Test
    fun `dropbox bare host normalizes and direct hosts are recognized`() {
        val codeless = cloud("https://dropbox.com/s/abc123/x")
        assertThat(codeless.normalizedUrl).isEqualTo("https://www.dropbox.com/s/abc123/x")
        assertThat(codeless.form).isEqualTo(CloudLinkForm.DROPBOX_SHARED_FILE)

        val dlHost = cloud("https://dl.dropbox.com/s/abc123/file.mp4?dl=1")
        assertThat(dlHost.form).isEqualTo(CloudLinkForm.DROPBOX_DIRECT_FILE)
        assertThat(dlHost.resourceId).isEqualTo("abc123")
        assertThat(dlHost.normalizedUrl).isEqualTo("https://dl.dropbox.com/s/abc123/file.mp4?dl=1")

        val userContentHost = cloud("https://dl.dropboxusercontent.com/s/abc123/file.mp4?dl=1")
        assertThat(userContentHost.form).isEqualTo(CloudLinkForm.DROPBOX_DIRECT_FILE)
        assertThat(userContentHost.normalizedUrl)
            .isEqualTo("https://dl.dropboxusercontent.com/s/abc123/file.mp4?dl=1")
    }

    @Test
    fun `dropbox short links personal pages and bad rlkey are handled honestly`() {
        val shortLink = unsupported("https://www.dropbox.com/l/abc123?dl=1")
        assertThat(shortLink.provider).isEqualTo(CloudProvider.DROPBOX)
        assertThat(shortLink.reason).isEqualTo(CloudUnsupportedReason.SHORT_LINK)

        val shortLinkNoSlash = unsupported("https://www.dropbox.com/l")
        assertThat(shortLinkNoSlash.reason).isEqualTo(CloudUnsupportedReason.SHORT_LINK)

        val home = unsupported("https://www.dropbox.com/home")
        assertThat(home.provider).isEqualTo(CloudProvider.DROPBOX)
        assertThat(home.reason).isEqualTo(CloudUnsupportedReason.PERSONAL_PAGE)

        val recents = unsupported("https://www.dropbox.com/recents")
        assertThat(recents.reason).isEqualTo(CloudUnsupportedReason.PERSONAL_PAGE)

        val bareHost = unsupported("https://www.dropbox.com")
        assertThat(bareHost.reason).isEqualTo(CloudUnsupportedReason.PERSONAL_PAGE)

        val rootSlash = unsupported("https://www.dropbox.com/")
        assertThat(rootSlash.reason).isEqualTo(CloudUnsupportedReason.UNRECOGNIZED_PATH)

        val sclBase = unsupported("https://www.dropbox.com/scl/fi/")
        assertThat(sclBase.reason).isEqualTo(CloudUnsupportedReason.UNRECOGNIZED_PATH)

        val badRlkey = cloud("https://www.dropbox.com/s/abc123/file?rlkey=not%20valid")
        assertThat(badRlkey.shareKey).isNull()
        assertThat(badRlkey.form).isEqualTo(CloudLinkForm.DROPBOX_SHARED_FILE)
    }

    // endregion

    // region MEGA

    @Test
    fun `mega file folder embed and legacy links classify with decryption keys`() {
        val file = cloud("https://mega.nz/file/AbCdEfGh#Key_1234567890-abcdef")
        assertThat(file.provider).isEqualTo(CloudProvider.MEGA)
        assertThat(file.form).isEqualTo(CloudLinkForm.MEGA_FILE)
        assertThat(file.resourceId).isEqualTo("AbCdEfGh")
        assertThat(file.resourceKind).isEqualTo(CloudResourceKind.FILE)
        assertThat(file.shareKey).isEqualTo("Key_1234567890-abcdef")
        assertThat(file.normalizedUrl).isEqualTo("https://mega.nz/file/AbCdEfGh")
        assertThat(file.normalizedUrl).doesNotContain("Key_1234567890")

        val folder = cloud("https://mega.nz/folder/AbCdEf#FolderKey_123")
        assertThat(folder.form).isEqualTo(CloudLinkForm.MEGA_FOLDER)
        assertThat(folder.resourceId).isEqualTo("AbCdEf")
        assertThat(folder.resourceKind).isEqualTo(CloudResourceKind.FOLDER)
        assertThat(folder.shareKey).isEqualTo("FolderKey_123")
        assertThat(folder.normalizedUrl).isEqualTo("https://mega.nz/folder/AbCdEf")

        val embed = cloud("https://mega.nz/embed/AbCdEf#Key_1234")
        assertThat(embed.form).isEqualTo(CloudLinkForm.MEGA_EMBED)
        assertThat(embed.resourceId).isEqualTo("AbCdEf")
        assertThat(embed.resourceKind).isEqualTo(CloudResourceKind.FILE)
        assertThat(embed.shareKey).isEqualTo("Key_1234")
        assertThat(embed.normalizedUrl).isEqualTo("https://mega.nz/file/AbCdEf")

        val legacyFile = cloud("https://mega.nz/#!AbCdEf123!LegacyKey_456")
        assertThat(legacyFile.form).isEqualTo(CloudLinkForm.MEGA_LEGACY_FILE)
        assertThat(legacyFile.resourceId).isEqualTo("AbCdEf123")
        assertThat(legacyFile.resourceKind).isEqualTo(CloudResourceKind.FILE)
        assertThat(legacyFile.shareKey).isEqualTo("LegacyKey_456")
        assertThat(legacyFile.normalizedUrl).isEqualTo("https://mega.nz/file/AbCdEf123")

        val legacyFolder = cloud("https://mega.co.nz/#F!FolderId123!FolderKey_123")
        assertThat(legacyFolder.form).isEqualTo(CloudLinkForm.MEGA_LEGACY_FOLDER)
        assertThat(legacyFolder.resourceId).isEqualTo("FolderId123")
        assertThat(legacyFolder.resourceKind).isEqualTo(CloudResourceKind.FOLDER)
        assertThat(legacyFolder.shareKey).isEqualTo("FolderKey_123")
        assertThat(legacyFolder.normalizedUrl).isEqualTo("https://mega.nz/folder/FolderId123")

        val megaIo = cloud("https://mega.io/file/AbCdEf#Key_1234")
        assertThat(megaIo.provider).isEqualTo(CloudProvider.MEGA)
        assertThat(megaIo.form).isEqualTo(CloudLinkForm.MEGA_FILE)

        val noKey = cloud("https://mega.nz/file/AbCdEf")
        assertThat(noKey.shareKey).isNull()
        assertThat(noKey.form).isEqualTo(CloudLinkForm.MEGA_FILE)
    }

    @Test
    fun `mega links missing ids or keys are rejected with a reason`() {
        val shortId = unsupported("https://mega.nz/file/abc")
        assertThat(shortId.provider).isEqualTo(CloudProvider.MEGA)
        assertThat(shortId.reason).isEqualTo(CloudUnsupportedReason.MISSING_RESOURCE_ID)

        val emptyFragment = unsupported("https://mega.nz/")
        assertThat(emptyFragment.reason).isEqualTo(CloudUnsupportedReason.MISSING_RESOURCE_ID)

        val bareLegacyKeyOnly = unsupported("https://mega.nz/#Key_123456")
        assertThat(bareLegacyKeyOnly.reason).isEqualTo(CloudUnsupportedReason.MISSING_RESOURCE_ID)

        val otherPath = unsupported("https://mega.nz/anything")
        assertThat(otherPath.reason).isEqualTo(CloudUnsupportedReason.UNRECOGNIZED_PATH)
    }

    // endregion

    // region non-cloud and normalization

    @Test
    fun `non-cloud hosts schemes and garbage never classify as cloud`() {
        val negatives = listOf(
            "",
            "   ",
            "not a url",
            "https://example.com/file.txt",
            "https://www.google.com/url?q=https://drive.google.com/file/d/0AbC/view",
            "https://evil.com/drive.google.com/file/d/0AbC/view",
            "https://drive.google.com.evil.com/file/d/0AbC/view",
            "https://notdrive.google.com/file/d/0AbC/view",
            "https://www.dropbox.com.evil.com/s/abc123/file",
            "https://mega.nz.evil.com/file/AbCdEf#Key_1234",
            "https://evil.com/?next=https://www.dropbox.com/s/abc123/file",
            "javascript:alert(1)",
            "ftp://drive.google.com/file/d/0AbC/view",
            "https://user:pass@drive.google.com/file/d/0AbC/view",
            "https://drive.google.com:8443/file/d/0AbC/view",
            "https://drive.google.com/file/d/0AbC/view with space",
            "https://drive.google.com/file/d/" + "a".repeat(9_000),
        )
        for (candidate in negatives) {
            val result = CloudUrlClassifier.classify(candidate)
            assertThat(result).isEqualTo(CloudUrlClassification.NotCloud)
            assertThat(result.isCloud).isFalse()
            assertThat(CloudUrlClassifier.classifyLink(candidate)).isNull()
            assertThat(CloudUrlClassifier.isCloudLink(candidate)).isFalse()
        }
    }

    @Test
    fun `copy artifacts case and default ports normalize to cloud links`() {
        val link = cloud("  <https://DRIVE.Google.COM:443/file/d/0AbC_View?usp=sharing>  ")
        assertThat(link.provider).isEqualTo(CloudProvider.GOOGLE_DRIVE)
        assertThat(link.resourceId).isEqualTo("0AbC_View")
        assertThat(link.normalizedUrl).isEqualTo("https://drive.google.com/file/d/0AbC_View")
        assertThat(CloudUrlClassifier.isCloudLink("  <https://DRIVE.Google.COM:443/file/d/0AbC_View>  ")).isTrue()

        val quoted = cloud("\"https://drive.google.com/file/d/0AbC_View\"")
        assertThat(quoted.resourceId).isEqualTo("0AbC_View")

        val schemeless = cloud("drive.google.com/file/d/0AbC_View")
        assertThat(schemeless.resourceId).isEqualTo("0AbC_View")
        assertThat(schemeless.normalizedUrl).isEqualTo("https://drive.google.com/file/d/0AbC_View")

        val protocolRelative = cloud("//drive.google.com/file/d/0AbC_View")
        assertThat(protocolRelative.resourceId).isEqualTo("0AbC_View")

        val trailingSlash = cloud("https://drive.google.com/file/d/0AbC_View/")
        assertThat(trailingSlash.resourceId).isEqualTo("0AbC_View")
        assertThat(trailingSlash.normalizedUrl).isEqualTo("https://drive.google.com/file/d/0AbC_View")

        val dropboxNoTracking = cloud("https://www.dropbox.com/s/abc123/file.mp4")
        assertThat(dropboxNoTracking.normalizedUrl).isEqualTo("https://www.dropbox.com/s/abc123/file.mp4")

        val httpScheme = cloud("http://drive.google.com/file/d/0AbC_View")
        assertThat(httpScheme.normalizedUrl).isEqualTo("https://drive.google.com/file/d/0AbC_View")

        val encodedTraversal = cloud("https://drive.google.com/file/d/0AbC_View/view")
        assertThat(encodedTraversal.resourceId).isEqualTo("0AbC_View")
    }

    @Test
    fun `unsupported classifications report provider and remain isCloud`() {
        val result = unsupported("https://www.dropbox.com/l/abc")
        assertThat(result.isCloud).isTrue()
        assertThat(result.provider).isEqualTo(CloudProvider.DROPBOX)
        assertThat(CloudUrlClassifier.classifyLink("https://www.dropbox.com/l/abc")).isNull()
    }

    @Test
    fun `cloud link toString redacts normalized url and share key`() {
        val link = cloud("https://www.dropbox.com/scl/fi/abc123/name?rlkey=TOPSECRETKEY&dl=0")
        val rendered = link.toString()
        assertThat(rendered).contains("DROPBOX")
        assertThat(rendered).contains("abc123")
        assertThat(rendered).doesNotContain("TOPSECRETKEY")
        assertThat(rendered).doesNotContain("dropbox.com")
        assertThat(rendered).contains("<redacted>")

        val noKey = cloud("https://drive.google.com/file/d/0AbC_View/view")
        assertThat(noKey.toString()).contains("shareKey=null")
        assertThat(noKey.toString()).doesNotContain("google.com")
    }

    // endregion
}
