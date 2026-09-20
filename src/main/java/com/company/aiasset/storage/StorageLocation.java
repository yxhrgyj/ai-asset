package com.company.aiasset.storage;

import java.nio.file.Path;
import java.util.UUID;

/** id 为空表示配置 NAS 之前的默认目录；其他位置由不可变登记记录定位。 */
public record StorageLocation(UUID id, Path root) {}
