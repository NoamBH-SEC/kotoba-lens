# Kotoba Lens frame generation: RIFE v4.6 on ncnn (Vulkan on the phone's GPU, CPU as a fallback).
# Builds libframegen.so for the Android app, or a small test program on a computer (-DFG_HOST_TEST=ON).
cmake_minimum_required(VERSION 3.18)
project(framegen CXX)

set(CMAKE_CXX_STANDARD 14)

if(NOT DEFINED ncnn_DIR)
    if(ANDROID)
        set(ncnn_DIR ${CMAKE_CURRENT_SOURCE_DIR}/ncnn/${ANDROID_ABI}/lib/cmake/ncnn)
    endif()
endif()
find_package(ncnn REQUIRED)

# The GPU shaders are kept as text and compiled when the app first uses them
macro(rife_add_shader SHADER_SRC)
    get_filename_component(SHADER_SRC_NAME_WE ${SHADER_SRC} NAME_WE)
    set(SHADER_COMP_HEADER ${CMAKE_CURRENT_BINARY_DIR}/${SHADER_SRC_NAME_WE}.comp.hex.h)
    add_custom_command(
        OUTPUT ${SHADER_COMP_HEADER}
        COMMAND ${CMAKE_COMMAND} -DSHADER_SRC=${CMAKE_CURRENT_SOURCE_DIR}/${SHADER_SRC} -DSHADER_COMP_HEADER=${SHADER_COMP_HEADER} -P "${CMAKE_CURRENT_SOURCE_DIR}/generate_shader_comp_header.cmake"
        DEPENDS ${CMAKE_CURRENT_SOURCE_DIR}/${SHADER_SRC}
        VERBATIM)
    set_source_files_properties(${SHADER_COMP_HEADER} PROPERTIES GENERATED TRUE)
    list(APPEND SHADER_HEADERS ${SHADER_COMP_HEADER})
endmacro()

foreach(s rife_preproc rife_postproc rife_preproc_tta rife_postproc_tta rife_flow_tta_avg rife_v2_flow_tta_avg
          rife_v4_flow_tta_avg rife_flow_tta_temporal_avg rife_v2_flow_tta_temporal_avg rife_v4_flow_tta_temporal_avg
          rife_out_tta_temporal_avg rife_v4_timestep rife_v4_timestep_tta warp warp_pack4 warp_pack8)
    rife_add_shader(${s}.comp)
endforeach()
add_custom_target(framegen_shaders DEPENDS ${SHADER_HEADERS})

set(FG_SOURCES framegen.cpp rife.cpp warp.cpp)

if(FG_HOST_TEST)
    add_executable(fgtest ${FG_SOURCES} fgtest.cpp)
    target_include_directories(fgtest PRIVATE ${CMAKE_CURRENT_BINARY_DIR} ${CMAKE_CURRENT_SOURCE_DIR})
    add_dependencies(fgtest framegen_shaders)
    target_link_libraries(fgtest ncnn)
else()
    add_library(framegen SHARED ${FG_SOURCES} framegen_jni.cpp)
    target_include_directories(framegen PRIVATE ${CMAKE_CURRENT_BINARY_DIR} ${CMAKE_CURRENT_SOURCE_DIR})
    add_dependencies(framegen framegen_shaders)
    target_link_libraries(framegen ncnn jnigraphics android log)
    # Our own files build with warnings as errors (rife.cpp and warp.cpp come from rife-ncnn-vulkan and are left as they are)
    set_source_files_properties(framegen.cpp framegen_jni.cpp PROPERTIES COMPILE_OPTIONS "-Wall;-Wextra;-Werror;-Wno-unused-parameter")
endif()
