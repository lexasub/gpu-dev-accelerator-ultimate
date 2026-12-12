/*
 * Copyright (c) 2026 Alex (github.com/lexasub).
 * Licensed under the Apache License, Version 2.0. See LICENSE for details.
 */
package com.gpudev.gpu.vulkaninfo

/** Real-shaped `vulkaninfo --summary` samples; pure data, no IntelliJ runtime needed. */
internal object VulkanFixtures {

    const val THREE_RTX_3060: String = """==========
VULKANINFO
==========

Vulkan Instance Version: 1.4.363


Instance Extensions: count = 2
-------------------------------
VK_EXT_acquire_drm_display             : extension revision 1
VK_KHR_surface                         : extension revision 25


Instance Layers: count = 1
--------------------------
VK_LAYER_KHRONOS_validation Khronos Validation Layer            1.4.312  version 1.4.312


Devices:
========
GPU0:
    apiVersion         = 1.4.312
    driverVersion      = 580.65.6.0
    vendorID           = 0x10de
    deviceID           = 0x2504
    deviceType         = PHYSICAL_DEVICE_TYPE_DISCRETE_GPU
    deviceName         = NVIDIA GeForce RTX 3060
    driverID           = DRIVER_ID_NVIDIA_PROPRIETARY
    driverName         = NVIDIA
    driverInfo         = 580.65.06
    conformanceVersion = 1.4.0.0
    deviceUUID         = 00000000-0000-0000-0000-000000000000
    driverUUID         = 00000000-0000-0000-0000-000000000000

GPU1:
    apiVersion         = 1.4.312
    driverVersion      = 580.65.6.0
    vendorID           = 0x10de
    deviceID           = 0x2504
    deviceType         = PHYSICAL_DEVICE_TYPE_DISCRETE_GPU
    deviceName         = NVIDIA GeForce RTX 3060
    driverID           = DRIVER_ID_NVIDIA_PROPRIETARY
    driverName         = NVIDIA
    driverInfo         = 580.65.06
    conformanceVersion = 1.4.0.0

GPU2:
    apiVersion         = 1.4.312
    driverVersion      = 580.65.6.0
    vendorID           = 0x10de
    deviceID           = 0x2504
    deviceType         = PHYSICAL_DEVICE_TYPE_DISCRETE_GPU
    deviceName         = NVIDIA GeForce RTX 3060
    driverID           = DRIVER_ID_NVIDIA_PROPRIETARY
    driverName         = NVIDIA
    driverInfo         = 580.65.06
    conformanceVersion = 1.4.0.0
"""

    const val MIXED_VENDORS: String = """Vulkan Instance Version: 1.4.363

Instance Layers: count = 1
--------------------------
VK_LAYER_KHRONOS_validation Khronos Validation Layer            1.4.312  version 1.4.312

Devices:
========
GPU0:
    apiVersion         = 1.4.312
    driverVersion      = 580.65.6.0
    vendorID           = 0x10de
    deviceID           = 0x2504
    deviceType         = PHYSICAL_DEVICE_TYPE_DISCRETE_GPU
    deviceName         = NVIDIA GeForce RTX 3060
    driverInfo         = 580.65.06

GPU1:
    apiVersion         = 1.4.289
    driverVersion      = 24.1.0
    vendorID           = 0x1002
    deviceID           = 0x744c
    deviceType         = PHYSICAL_DEVICE_TYPE_DISCRETE_GPU
    deviceName         = AMD Radeon RX 7900 XTX (RADV NAVI31)
    driverInfo         = Mesa 24.1.0 (LLVM 18.1.8)

GPU2:
    apiVersion         = 1.3.289
    driverVersion      = 24.0.9
    vendorID           = 0x8086
    deviceID           = 0x3e92
    deviceType         = PHYSICAL_DEVICE_TYPE_INTEGRATED_GPU
    deviceName         = Intel(R) UHD Graphics 630 (CFL GT2)
    driverInfo         = Mesa 24.0.9
"""

    const val MINIMAL_DEVICE: String = """Vulkan Instance Version: 1.3.275

Devices:
========
GPU0:
    apiVersion   = 1.3.275
    vendorID     = 0x5143
    deviceName   = Adreno (TM) 740
    deviceType   = PHYSICAL_DEVICE_TYPE_INTEGRATED_GPU
"""

    const val ONE_UNKNOWN_DEVICE: String = """Vulkan Instance Version: 1.3.275

Devices:
========
GPU0:
    apiVersion = 1.3.275
    vendorID   = 0xffff
"""

    const val LOCAL_NO_GPU: String =
        "MESA: info: could not get caps: Function not implemented\n" +
            "ERROR: [Loader Message] Code 0 : setup_loader_term_phys_devs:  " +
            "Failed to detect any valid GPUs in the current config\n" +
            "ERROR at /usr/src/debug/vulkan-tools/Vulkan-Tools/vulkaninfo/./vulkaninfo.h:249:" +
            "vkEnumeratePhysicalDevices failed with ERROR_INITIALIZATION_FAILED"

    const val FOUND_NO_DRIVERS: String = "Found no drivers!"

    const val INCOMPATIBLE_DRIVER: String =
        "ERROR at /build/vulkan-tools/src/Vulkan-Tools/vulkaninfo/vulkaninfo.h:249:" +
            "vkCreateInstance failed with ERROR_INCOMPATIBLE_DRIVER"

    const val CANNOT_CREATE_INSTANCE: String =
        "Cannot create Vulkan instance.\n" +
            "This problem is often caused by a faulty installation of the Vulkan driver."

    const val COMMAND_NOT_FOUND: String =
        "Cannot run program \"vulkaninfo\" (in directory \"/home/user/project\"): " +
            "error=2, No such file or directory"

    const val REMOTE_COMMAND_NOT_FOUND: String = "vulkaninfo: command not found"
}
