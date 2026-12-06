#include <dlfcn.h>
#include <jni.h>
#include <vulkan/vulkan.h>

#include <string>
#include <vector>

namespace {

// libvulkan stays loaded for the life of the process: some drivers crash when the loader is
// unloaded and loaded again, and the game loads it later anyway.
void* vulkanLibrary() {
    static void* handle = dlopen("libvulkan.so", RTLD_NOW | RTLD_LOCAL);
    return handle;
}

struct Probe {
    uint32_t apiVersion = 0;
    uint32_t driverVersion = 0;
    uint32_t vendorId = 0;
    uint32_t deviceType = 0;
    std::string deviceName;
    std::vector<std::string> extensions;
    std::vector<std::string> features;
    bool featuresQueried = false;
};

bool hasExtension(const std::vector<std::string>& extensions, const char* name) {
    for (const auto& ext : extensions) {
        if (ext == name) return true;
    }
    return false;
}

// The features Minecraft's Vulkan backend requires, read the way it reads them: the core structs from 1.2 up,
// and each extension's struct only when the device lists that extension.
void probeFeatures(PFN_vkGetInstanceProcAddr getInstanceProcAddr, VkInstance instance, VkPhysicalDevice device,
                   uint32_t apiVersion, Probe& out) {
    if (apiVersion < VK_API_VERSION_1_2) return;
    auto getFeatures2 = reinterpret_cast<PFN_vkGetPhysicalDeviceFeatures2>(
        getInstanceProcAddr(instance, "vkGetPhysicalDeviceFeatures2"));
    if (getFeatures2 == nullptr) return;

    VkPhysicalDeviceVulkan11Features v11{};
    v11.sType = VK_STRUCTURE_TYPE_PHYSICAL_DEVICE_VULKAN_1_1_FEATURES;
    VkPhysicalDeviceVulkan12Features v12{};
    v12.sType = VK_STRUCTURE_TYPE_PHYSICAL_DEVICE_VULKAN_1_2_FEATURES;
    VkPhysicalDeviceSynchronization2Features sync2{};
    sync2.sType = VK_STRUCTURE_TYPE_PHYSICAL_DEVICE_SYNCHRONIZATION_2_FEATURES;
    VkPhysicalDeviceDynamicRenderingFeatures dynamicRendering{};
    dynamicRendering.sType = VK_STRUCTURE_TYPE_PHYSICAL_DEVICE_DYNAMIC_RENDERING_FEATURES;
    VkPhysicalDeviceVertexAttributeDivisorFeaturesEXT divisor{};
    divisor.sType = VK_STRUCTURE_TYPE_PHYSICAL_DEVICE_VERTEX_ATTRIBUTE_DIVISOR_FEATURES_EXT;

    VkPhysicalDeviceFeatures2 features{};
    features.sType = VK_STRUCTURE_TYPE_PHYSICAL_DEVICE_FEATURES_2;
    void** tail = &features.pNext;
    auto chain = [&tail](auto& next) {
        *tail = &next;
        tail = &next.pNext;
    };
    chain(v11);
    chain(v12);
    if (hasExtension(out.extensions, "VK_KHR_synchronization2")) chain(sync2);
    if (hasExtension(out.extensions, "VK_KHR_dynamic_rendering")) chain(dynamicRendering);
    if (hasExtension(out.extensions, "VK_EXT_vertex_attribute_divisor")) chain(divisor);
    getFeatures2(device, &features);

    auto add = [&out](bool on, const char* name) {
        if (on) out.features.emplace_back(name);
    };
    add(features.features.multiDrawIndirect, "multiDrawIndirect");
    add(features.features.drawIndirectFirstInstance, "drawIndirectFirstInstance");
    add(features.features.samplerAnisotropy, "samplerAnisotropy");
    add(v11.shaderDrawParameters, "shaderDrawParameters");
    add(v12.timelineSemaphore, "timelineSemaphore");
    add(v12.hostQueryReset, "hostQueryReset");
    add(sync2.synchronization2, "synchronization2");
    add(dynamicRendering.dynamicRendering, "dynamicRendering");
    add(divisor.vertexAttributeInstanceRateDivisor, "vertexAttributeInstanceRateDivisor");
    out.featuresQueried = true;
}

int typeRank(VkPhysicalDeviceType type) {
    switch (type) {
        case VK_PHYSICAL_DEVICE_TYPE_INTEGRATED_GPU: return 4;
        case VK_PHYSICAL_DEVICE_TYPE_DISCRETE_GPU: return 3;
        case VK_PHYSICAL_DEVICE_TYPE_VIRTUAL_GPU: return 2;
        case VK_PHYSICAL_DEVICE_TYPE_OTHER: return 1;
        default: return 0;
    }
}

bool probe(Probe& out) {
    void* library = vulkanLibrary();
    if (library == nullptr) return false;

    auto getInstanceProcAddr =
        reinterpret_cast<PFN_vkGetInstanceProcAddr>(dlsym(library, "vkGetInstanceProcAddr"));
    if (getInstanceProcAddr == nullptr) return false;

    auto createInstance = reinterpret_cast<PFN_vkCreateInstance>(
        getInstanceProcAddr(VK_NULL_HANDLE, "vkCreateInstance"));
    if (createInstance == nullptr) return false;

    uint32_t instanceVersion = VK_API_VERSION_1_0;
    auto enumerateInstanceVersion = reinterpret_cast<PFN_vkEnumerateInstanceVersion>(
        getInstanceProcAddr(VK_NULL_HANDLE, "vkEnumerateInstanceVersion"));
    if (enumerateInstanceVersion != nullptr) enumerateInstanceVersion(&instanceVersion);

    VkApplicationInfo app{};
    app.sType = VK_STRUCTURE_TYPE_APPLICATION_INFO;
    app.pApplicationName = "PhoneLauncher device check";
    app.apiVersion = instanceVersion;

    VkInstanceCreateInfo info{};
    info.sType = VK_STRUCTURE_TYPE_INSTANCE_CREATE_INFO;
    info.pApplicationInfo = &app;

    VkInstance instance = VK_NULL_HANDLE;
    if (createInstance(&info, nullptr, &instance) != VK_SUCCESS || instance == VK_NULL_HANDLE) return false;

    auto destroyInstance = reinterpret_cast<PFN_vkDestroyInstance>(
        getInstanceProcAddr(instance, "vkDestroyInstance"));
    auto enumerateDevices = reinterpret_cast<PFN_vkEnumeratePhysicalDevices>(
        getInstanceProcAddr(instance, "vkEnumeratePhysicalDevices"));
    auto getProperties = reinterpret_cast<PFN_vkGetPhysicalDeviceProperties>(
        getInstanceProcAddr(instance, "vkGetPhysicalDeviceProperties"));
    auto enumerateExtensions = reinterpret_cast<PFN_vkEnumerateDeviceExtensionProperties>(
        getInstanceProcAddr(instance, "vkEnumerateDeviceExtensionProperties"));

    bool found = false;
    if (enumerateDevices != nullptr && getProperties != nullptr && enumerateExtensions != nullptr) {
        uint32_t count = 0;
        enumerateDevices(instance, &count, nullptr);
        std::vector<VkPhysicalDevice> devices(count);
        if (count > 0 && enumerateDevices(instance, &count, devices.data()) >= VK_SUCCESS) {
            devices.resize(count);
            VkPhysicalDevice best = VK_NULL_HANDLE;
            VkPhysicalDeviceProperties bestProps{};
            for (VkPhysicalDevice device : devices) {
                VkPhysicalDeviceProperties props{};
                getProperties(device, &props);
                bool better = best == VK_NULL_HANDLE ||
                              typeRank(props.deviceType) > typeRank(bestProps.deviceType) ||
                              (typeRank(props.deviceType) == typeRank(bestProps.deviceType) &&
                               props.apiVersion > bestProps.apiVersion);
                if (better) {
                    best = device;
                    bestProps = props;
                }
            }
            if (best != VK_NULL_HANDLE) {
                out.apiVersion = bestProps.apiVersion;
                out.driverVersion = bestProps.driverVersion;
                out.vendorId = bestProps.vendorID;
                out.deviceType = static_cast<uint32_t>(bestProps.deviceType);
                out.deviceName = bestProps.deviceName;
                uint32_t extCount = 0;
                enumerateExtensions(best, nullptr, &extCount, nullptr);
                std::vector<VkExtensionProperties> exts(extCount);
                if (extCount > 0 && enumerateExtensions(best, nullptr, &extCount, exts.data()) >= VK_SUCCESS) {
                    exts.resize(extCount);
                    for (const auto& ext : exts) out.extensions.emplace_back(ext.extensionName);
                }
                probeFeatures(getInstanceProcAddr, instance, best, bestProps.apiVersion, out);
                found = true;
            }
        }
    }

    if (destroyInstance != nullptr) destroyInstance(instance, nullptr);
    return found;
}

}  // namespace

extern "C" JNIEXPORT jobjectArray JNICALL
Java_com_phonelauncher_device_VulkanNative_probe(JNIEnv* env, jobject /* this */) {
    Probe result;
    if (!probe(result)) return nullptr;

    std::vector<std::string> fields = {
        std::to_string(result.apiVersion),
        std::to_string(result.driverVersion),
        std::to_string(result.vendorId),
        std::to_string(result.deviceType),
        result.deviceName,
    };
    fields.insert(fields.end(), result.extensions.begin(), result.extensions.end());
    if (result.featuresQueried) {
        fields.emplace_back("features:queried");
        for (const auto& feature : result.features) fields.emplace_back("feature:" + feature);
    }

    jclass stringClass = env->FindClass("java/lang/String");
    if (stringClass == nullptr) return nullptr;
    jobjectArray array = env->NewObjectArray(static_cast<jsize>(fields.size()), stringClass, nullptr);
    if (array == nullptr) return nullptr;
    for (size_t i = 0; i < fields.size(); ++i) {
        jstring value = env->NewStringUTF(fields[i].c_str());
        if (value == nullptr) return nullptr;
        env->SetObjectArrayElement(array, static_cast<jsize>(i), value);
        env->DeleteLocalRef(value);
    }
    return array;
}
