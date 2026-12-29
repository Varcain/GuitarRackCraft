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

include(VarcainAmp)
set(_cm_src "${THIRD_PARTY}/california-modern.lv2")
set(_cm_assets "${ASSETS_DIR}/california_modern.lv2")
set(_cm_build "${CMAKE_BINARY_DIR}/california_modern")
set(_cm_uri "https://faustlv2.bitbucket.io/california_modern")
file(MAKE_DIRECTORY "${_cm_build}/include" "${_cm_assets}")

# Append the upstream X11 UI and MODGUI declarations to Faust's manifest.
grc_configure_inputs("${_cm_src}/ui/manifest.ttl" "${_cm_src}/modgui/modgui.ttl")
file(READ "${_cm_src}/ui/manifest.ttl" _cm_ui)
grc_write_if_changed("${_cm_assets}/manifest.ttl"
"@prefix lv2: <http://lv2plug.in/ns/lv2core#> .
@prefix rdfs: <http://www.w3.org/2000/01/rdf-schema#> .

<${_cm_uri}> a lv2:Plugin ;
    lv2:binary <california_modern.so> ;
    rdfs:seeAlso <california_modern.ttl> .

${_cm_ui}")

varcain_stage_modgui(california_modern "${_cm_src}" "${_cm_src}/modgui"
    mod-panel mod-power dial mod-screenshot)
file(READ "${_cm_src}/modgui/modgui.ttl" _cm_mod)
string(REPLACE "icon.html" "icon-california_modern.html" _cm_mod "${_cm_mod}")
string(REPLACE "panel.css" "stylesheet-california_modern.css" _cm_mod "${_cm_mod}")
string(REPLACE "thumbnail.png" "thumbnail-california_modern.png" _cm_mod "${_cm_mod}")
grc_write_if_changed("${_cm_assets}/modgui.ttl" "${_cm_mod}")

# Cross-build faust2lv2's double-precision DSP. The same source and plugin
# definitions also produce a host executable that prints the port metadata.
find_program(FAUST faust REQUIRED)
find_program(HOST_CXX g++ c++ REQUIRED)
execute_process(COMMAND "${FAUST}" -archdir OUTPUT_VARIABLE _cm_arch
    OUTPUT_STRIP_TRAILING_WHITESPACE COMMAND_ERROR_IS_FATAL ANY)
file(GLOB _cm_libs CONFIGURE_DEPENDS "${_cm_src}/faust/*.lib")
set(_cm_cpp "${_cm_build}/california_modern.cpp")
set(_cm_dsp "${_cm_src}/faust/california_modern.dsp")
add_custom_command(OUTPUT "${_cm_cpp}"
    COMMAND "${FAUST}" -i -a "${_cm_arch}/lv2.cpp" -cn california_modern
        -double -I "${_cm_src}/faust" "${_cm_dsp}" -o "${_cm_cpp}"
    DEPENDS "${_cm_dsp}" ${_cm_libs} "${FAUST}" "${_cm_arch}/lv2.cpp"
    VERBATIM)

set(_cm_defs "${_cm_build}/defines.h")
grc_write_if_changed("${_cm_defs}"
    "#define PLUGIN_URI \"${_cm_uri}\"\n"
    "#define FAUST_META 1\n#define FAUST_MIDICC 1\n#define FAUST_MIDISYNC 1\n"
    "#define FAUST_MTS 1\n#define FAUST_UI 0\n#define VOICE_CTRLS 1\n#define DLLEXT \".so\"\n")
set(_cm_ttl "${_cm_assets}/california_modern.ttl")
set(_cm_ttlgen "${_cm_build}/ttlgen")
set(_cm_ttl_script "${CMAKE_CURRENT_LIST_DIR}/../modules/CaliforniaModernTTL.cmake")
add_custom_command(OUTPUT "${_cm_ttl}"
    COMMAND "${HOST_CXX}" -std=c++17 -include "${_cm_defs}"
        "-I${LV2_COMPAT_DIR}" "-I${LV2_INCLUDE}" "${_cm_cpp}" -o "${_cm_ttlgen}"
    COMMAND "${CMAKE_COMMAND}" "-DTTLGEN=${_cm_ttlgen}" "-DOUTPUT=${_cm_ttl}" -P "${_cm_ttl_script}"
    DEPENDS "${_cm_cpp}" "${_cm_defs}" "${HOST_CXX}" "${_cm_ttl_script}"
    VERBATIM)
add_custom_target(california_modern_ttl DEPENDS "${_cm_ttl}")

# Only expose Boost's header tree to the NDK.
file(CREATE_LINK "/usr/include/boost" "${_cm_build}/include/boost" SYMBOLIC)
add_library(california_modern_dsp SHARED "${_cm_cpp}")
lv2_set_dsp_properties(california_modern_dsp california_modern "${_cm_build}")
target_include_directories(california_modern_dsp PRIVATE
    "${_cm_build}/include" "${LV2_COMPAT_DIR}" "${LV2_INCLUDE}")
target_compile_options(california_modern_dsp PRIVATE
    -include "${_cm_defs}" -fno-fast-math -ffp-contract=off -fwrapv)

varcain_add_editor(california_modern "${_cm_src}" "${_cm_src}/vst3" panel pointer power)
lv2_sync_dsp_ui(NAME california_modern OUTPUT_NAME california_modern BUILD_DIR "${_cm_build}"
    DSP_TARGET california_modern_dsp UI_TARGET california_modern_ui)
add_dependencies(california_modern_done california_modern_ttl)
