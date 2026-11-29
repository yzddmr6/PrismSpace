package com.yzddmr6.prismspace.prism.model

data class AppPolicy(
    val fileAccess: FileAccessMode = FileAccessMode.Isolated,
    val background: BackgroundPolicy = BackgroundPolicy.SystemDefault,
    val network: NetworkPolicy = NetworkPolicy.SystemDefault,
    val notifications: NotificationPolicy = NotificationPolicy.SystemDefault,
    val crossSpaceOpen: CrossSpaceOpenPolicy = CrossSpaceOpenPolicy.AskEveryTime,
    val restrictedPermissions: Set<PermissionRestriction> = emptySet(),
) { val permissionsRestricted: Int get() = restrictedPermissions.size }

enum class FileAccessMode {
    Isolated,
    ImportExportOnly,
    SharedMedia,
    SharedFolder,
}

enum class BackgroundPolicy {
    SystemDefault,
    FreezeWhenIdle,
    Suspended,
    BlockBackground,
}

enum class NetworkPolicy {
    SystemDefault,
    BlockBackground,
    BlockAll,
}

enum class NotificationPolicy {
    SystemDefault,
    HideInCloneSpace,
    Allow,
}

enum class CrossSpaceOpenPolicy {
    AskEveryTime,
    PreferMain,
    PreferClone,
}

enum class PermissionRestriction {
    Contacts,
    Location,
    Camera,
    Microphone,
    Photos,
    Files,
}
