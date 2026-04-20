cmake_minimum_required(VERSION 3.22.1)

project("mesin")

add_library(mesin SHARED mesin.c)

find_library(log-lib log)
target_link_libraries(mesin ${log-lib})

target_compile_options(mesin PRIVATE
    -Wall -Wextra -Werror
    -Wno-unused-parameter
    -fvisibility=hidden
    -O2
)
