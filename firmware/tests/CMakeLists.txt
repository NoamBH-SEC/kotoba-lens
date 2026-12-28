# Host-side tests for the clip firmware's portable code (no ESP32, camera, Wi-Fi, Bluetooth or microphone).
#   cmake -S firmware/tests -B build/fwtests && cmake --build build/fwtests && ctest --test-dir build/fwtests -V
cmake_minimum_required(VERSION 3.16)
project(kotoba_firmware_tests CXX)
set(CMAKE_CXX_STANDARD 17)
set(CMAKE_CXX_STANDARD_REQUIRED ON)
add_executable(fwtests test_main.cpp test_config.cpp test_lifecycle.cpp test_helpers.cpp test_ota.cpp test_speech_end.cpp test_voice.cpp test_card.cpp test_stream.cpp test_camera.cpp test_status.cpp test_push.cpp test_only.cpp)
target_compile_options(fwtests PRIVATE -Wall -Wextra -Werror -Wno-unused-function -fsanitize=address,undefined -fno-omit-frame-pointer)
target_link_options(fwtests PRIVATE -fsanitize=address,undefined)
find_package(Threads REQUIRED)
target_link_libraries(fwtests PRIVATE Threads::Threads)
enable_testing()
add_test(NAME fwtests COMMAND fwtests)
