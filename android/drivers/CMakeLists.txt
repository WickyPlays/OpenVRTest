cmake_minimum_required(VERSION 3.16)
project(driver_androidhand LANGUAGES CXX)

set(CMAKE_CXX_STANDARD 17)
set(CMAKE_CXX_STANDARD_REQUIRED ON)

add_library(driver_androidhand SHARED src/driver_androidhand.cpp)

target_include_directories(driver_androidhand PRIVATE include)
target_link_libraries(driver_androidhand PRIVATE ws2_32)

set_target_properties(driver_androidhand PROPERTIES
    PREFIX ""
    OUTPUT_NAME "driver_androidhand"
)