cmake_minimum_required(VERSION 3.22.1)
project(deviceprobe CXX)

add_library(deviceprobe SHARED vulkan_probe.cpp)
target_compile_definitions(deviceprobe PRIVATE VK_NO_PROTOTYPES)
target_compile_options(deviceprobe PRIVATE -Wall -Werror -fno-exceptions -fno-rtti)
target_link_options(deviceprobe PRIVATE "-Wl,-z,max-page-size=16384")
target_link_libraries(deviceprobe PRIVATE dl log)
