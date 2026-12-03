cmake_minimum_required(VERSION 3.22.1)
project(zangband C)

# Zangband sources live in third_party (shared with the desktop test build)
set(ZSRC ${CMAKE_CURRENT_SOURCE_DIR}/../../../../../third_party/zangband/src)

file(GLOB GAME_SRCS ${ZSRC}/*.c)
# Drop the desktop front ends and their helpers
list(FILTER GAME_SRCS EXCLUDE REGEX ".*/main(-[a-z-]+)?\\.c$")
list(FILTER GAME_SRCS EXCLUDE REGEX ".*/readdib\\.c$")
list(FILTER GAME_SRCS EXCLUDE REGEX ".*/maid-x11\\.c$")

# Lua as listed in makefile.std (LUAOBJS)
set(LUA_NAMES lapi ldebug lmem lstrlib lvm tolua_lb lauxlib ldo lobject ltable
    lzio tolua_rg lbaselib lfunc lparser ltests tolua_bd tolua_tm lcode lgc
    lstate ltm tolua_eh tolua_tt ldblib llex lstring lundump tolua_gp)
set(LUA_SRCS "")
foreach(n ${LUA_NAMES})
    list(APPEND LUA_SRCS ${ZSRC}/lua/${n}.c)
endforeach()

add_library(zangband SHARED main-android.c ${GAME_SRCS} ${LUA_SRCS})
target_include_directories(zangband PRIVATE ${ZSRC} ${ZSRC}/lua)
target_compile_definitions(zangband PRIVATE HAVE_MKSTEMP HAVE_USLEEP)
target_compile_options(zangband PRIVATE -O2 -w -fno-strict-aliasing)
target_link_libraries(zangband log m)
