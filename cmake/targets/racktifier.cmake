# Copyright (C) 2026 Kamil Lulko <kamil.lulko@gmail.com>
#
# This file is part of Guitar RackCraft.
#
# Guitar RackCraft is free software: you can redistribute it and/or modify
# it under the terms of the GNU General Public License as published by
# the Free Software Foundation, either version 3 of the License, or
# (at your option) any later version.
#
# Guitar RackCraft is distributed in the hope that it will be useful,
# but WITHOUT ANY WARRANTY; without even the implied warranty of
# MERCHANTABILITY or FITNESS FOR A PARTICULAR PURPOSE. See the
# GNU General Public License for more details.
#
# You should have received a copy of the GNU General Public License
# along with Guitar RackCraft. If not, see <https://www.gnu.org/licenses/>.

# =============================================================================
set(_rt_src "${THIRD_PARTY}/Racktifier.lv2")
set(_rt_assets "${ASSETS_DIR}/racktifier.lv2")
set(_rt_build "${CMAKE_BINARY_DIR}/racktifier")

include(VarcainAmp)
lv2_stage_bundle("${_rt_assets}" TTL_DIR "${_rt_src}/lv2" TTLS racktifier.ttl modgui.ttl)
varcain_stage_modgui(racktifier "${_rt_src}" "${_rt_src}/lv2/modgui"
    mod-panel dial mod-channel mod-mode screenshot)

# Use upstream's host solvers and NumPy table generators in an isolated
# working directory. Only the two DSP headers are needed, avoiding DPF fetches.
find_program(FAUST faust REQUIRED)
find_program(HOST_CXX g++ c++ REQUIRED)
find_program(HOST_MAKE make REQUIRED)
file(MAKE_DIRECTORY "${_rt_build}")
foreach(_input Makefile design faust)
    file(CREATE_LINK "${_rt_src}/${_input}" "${_rt_build}/${_input}" SYMBOLIC)
endforeach()
file(GLOB_RECURSE _rt_inputs CONFIGURE_DEPENDS "${_rt_src}/design/*" "${_rt_src}/faust/*")
set(_rt_headers "${_rt_build}/build/racktifier.hpp" "${_rt_build}/build/balance.hpp")
add_custom_command(
    OUTPUT ${_rt_headers}
    COMMAND "${HOST_MAKE}" -B "CXX=${HOST_CXX}" "FAUST=${FAUST}"
        "CXXFLAGS=-O2 -Iinclude" build/racktifier.hpp build/balance.hpp
    WORKING_DIRECTORY "${_rt_build}"
    DEPENDS ${_rt_inputs} "${_rt_src}/Makefile" "${FAUST}" "${HOST_CXX}"
    COMMENT "Generating Racktifier tables and Faust DSP headers"
    VERBATIM
)

# Expose only Faust's portable headers to the NDK, never the host libc headers.
execute_process(COMMAND "${FAUST}" -includedir OUTPUT_VARIABLE _rt_include
    OUTPUT_STRIP_TRAILING_WHITESPACE COMMAND_ERROR_IS_FATAL ANY)
file(MAKE_DIRECTORY "${_rt_build}/include")
file(CREATE_LINK "${_rt_include}/faust" "${_rt_build}/include/faust" SYMBOLIC)

add_library(racktifier_dsp SHARED "${_rt_src}/lv2/racktifier.cpp" ${_rt_headers})
lv2_set_dsp_properties(racktifier_dsp "racktifier" "${_rt_build}")
target_include_directories(racktifier_dsp PRIVATE "${LV2_INCLUDE}" "${_rt_build}/include" "${_rt_build}/build")
target_compile_options(racktifier_dsp PRIVATE -fno-fast-math -ffp-contract=off)

varcain_add_editor(racktifier "${_rt_src}" "${_rt_src}/ui" panel pointer channel mode)
lv2_sync_dsp_ui(NAME racktifier OUTPUT_NAME racktifier BUILD_DIR "${_rt_build}"
    DSP_TARGET racktifier_dsp UI_TARGET racktifier_ui)
