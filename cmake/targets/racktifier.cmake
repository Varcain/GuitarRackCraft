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

# ModguiScreen derives the stylesheet name from icon-<name>.html, and the
# browser looks for thumbnail-<name>.png.
lv2_stage_bundle("${_rt_assets}" TTL_DIR "${_rt_src}/lv2" TTLS racktifier.ttl modgui.ttl)
configure_file("${_rt_src}/lv2/modgui/icon.html" "${_rt_assets}/modgui/icon-racktifier.html" COPYONLY)
configure_file("${_rt_src}/lv2/modgui/panel.css" "${_rt_assets}/modgui/stylesheet-racktifier.css" COPYONLY)
configure_file("${_rt_src}/ui/art/thumbnail.png" "${_rt_assets}/modgui/thumbnail-racktifier.png" COPYONLY)
foreach(_image mod-panel dial mod-channel mod-mode screenshot)
    configure_file("${_rt_src}/ui/art/${_image}.png" "${_rt_assets}/modgui/${_image}.png" COPYONLY)
endforeach()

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

# Build the original LV2 editor with the DPF checkout already used by AIDA-X.
# Select its Cairo backend explicitly so pkg-config never picks up host libraries.
set(_rt_dpf "${THIRD_PARTY}/AIDA-X/modules/dpf")
set(_rt_dgl_sources Application ApplicationPrivateData Color EventHandlers Geometry
    ImageBase ImageBaseWidgets Layout SubWidget SubWidgetPrivateData TopLevelWidget
    TopLevelWidgetPrivateData Widget WidgetPrivateData Window WindowPrivateData Cairo pugl)
list(TRANSFORM _rt_dgl_sources PREPEND "${_rt_dpf}/dgl/src/")
list(TRANSFORM _rt_dgl_sources APPEND ".cpp")

# Provide Editor.cpp's artwork.inc API with the NDK linker, like xputty.
set(_rt_art_objects "")
set(_rt_art_header "")
foreach(_name panel pointer channel mode)
    set(_png "${_rt_src}/ui/art/${_name}.png")
    set(_obj "${_rt_build}/${_name}.o")
    add_custom_command(OUTPUT "${_obj}"
        COMMAND ${NDK_LD} -r -b binary -m aarch64linux "${_name}.png" -o "${_obj}"
        WORKING_DIRECTORY "${_rt_src}/ui/art"
        DEPENDS "${_png}" VERBATIM)
    list(APPEND _rt_art_objects "${_obj}")
    grc_configure_inputs("${_png}")
    file(SIZE "${_png}" _size)
    string(APPEND _rt_art_header
        "extern \"C\" const unsigned char _binary_${_name}_png_start[];\n"
        "constexpr auto ${_name}_png = _binary_${_name}_png_start;\n"
        "constexpr unsigned ${_name}_png_len = ${_size};\n")
endforeach()
grc_write_if_changed("${_rt_build}/artwork.inc" "${_rt_art_header}")

add_library(racktifier_ui SHARED "${_rt_src}/ui/Editor.cpp"
    "${_rt_dpf}/distrho/DistrhoUIMain.cpp" ${_rt_dgl_sources} ${_rt_art_objects})
add_dependencies(racktifier_ui x11_sysroot)
lv2_set_dsp_properties(racktifier_ui "racktifier_ui" "${_rt_build}")
target_compile_options(racktifier_ui PRIVATE -fno-fast-math)
target_compile_definitions(racktifier_ui PRIVATE DISTRHO_PLUGIN_TARGET_LV2
    DGL_CAIRO HAVE_CAIRO HAVE_DGL HAVE_X11 DGL_NO_SHARED_RESOURCES)
target_include_directories(racktifier_ui PRIVATE "${_rt_src}/ui" "${_rt_build}"
    "${_rt_dpf}/distrho" "${_rt_dpf}/dgl" "${_rt_dpf}/dgl/src/pugl-upstream/include"
    "${X11_SYSROOT}/include" "${X11_SYSROOT}/include/cairo")
target_link_libraries(racktifier_ui PRIVATE grc_x11_ui_libs Xext Xrandr)

lv2_sync_dsp_ui(NAME racktifier OUTPUT_NAME racktifier BUILD_DIR "${_rt_build}"
    DSP_TARGET racktifier_dsp UI_TARGET racktifier_ui)
