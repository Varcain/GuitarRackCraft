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

include_guard(GLOBAL)

# ModguiScreen derives the stylesheet name from icon-<name>.html, and the
# browser looks for thumbnail-<name>.png. Remaining arguments are PNG stems.
function(varcain_stage_modgui name src mod_dir)
    set(dest "${ASSETS_DIR}/${name}.lv2")
    configure_file("${mod_dir}/icon.html" "${dest}/modgui/icon-${name}.html" COPYONLY)
    configure_file("${mod_dir}/panel.css" "${dest}/modgui/stylesheet-${name}.css" COPYONLY)
    configure_file("${src}/ui/art/thumbnail.png" "${dest}/modgui/thumbnail-${name}.png" COPYONLY)
    foreach(_image IN LISTS ARGN)
        configure_file("${src}/ui/art/${_image}.png" "${dest}/modgui/${_image}.png" COPYONLY)
    endforeach()
endfunction()

# info_dir contains DistrhoPluginInfo.h. Remaining arguments are artwork stems.
function(varcain_add_editor name src info_dir)
    set(build "${CMAKE_BINARY_DIR}/${name}")
    # Build the original LV2 editor with the DPF checkout already used by AIDA-X.
    # Select its Cairo backend explicitly so pkg-config never picks up host libraries.
    set(_dpf "${THIRD_PARTY}/AIDA-X/modules/dpf")
    set(_dgl_sources Application ApplicationPrivateData Color EventHandlers Geometry
        ImageBase ImageBaseWidgets Layout SubWidget SubWidgetPrivateData TopLevelWidget
        TopLevelWidgetPrivateData Widget WidgetPrivateData Window WindowPrivateData Cairo pugl)
    list(TRANSFORM _dgl_sources PREPEND "${_dpf}/dgl/src/")
    list(TRANSFORM _dgl_sources APPEND ".cpp")

    # Provide Editor.cpp's artwork.inc API with the NDK linker, like xputty.
    set(_art_objects "")
    set(_art_header "")
    foreach(_name IN LISTS ARGN)
        set(_png "${src}/ui/art/${_name}.png")
        set(_obj "${build}/${_name}.o")
        add_custom_command(OUTPUT "${_obj}"
            COMMAND ${NDK_LD} -r -b binary -m aarch64linux "${_name}.png" -o "${_obj}"
            WORKING_DIRECTORY "${src}/ui/art"
            DEPENDS "${_png}" VERBATIM)
        list(APPEND _art_objects "${_obj}")
        grc_configure_inputs("${_png}")
        file(SIZE "${_png}" _size)
        string(APPEND _art_header
            "extern \"C\" const unsigned char _binary_${_name}_png_start[];\n"
            "constexpr auto ${_name}_png = _binary_${_name}_png_start;\n"
            "constexpr unsigned ${_name}_png_len = ${_size};\n")
    endforeach()
    grc_write_if_changed("${build}/artwork.inc" "${_art_header}")

    add_library(${name}_ui SHARED "${src}/ui/Editor.cpp"
        "${_dpf}/distrho/DistrhoUIMain.cpp" ${_dgl_sources} ${_art_objects})
    add_dependencies(${name}_ui x11_sysroot)
    lv2_set_dsp_properties(${name}_ui "${name}_ui" "${build}")
    target_compile_options(${name}_ui PRIVATE -fno-fast-math)
    target_compile_definitions(${name}_ui PRIVATE DISTRHO_PLUGIN_TARGET_LV2
        DGL_CAIRO HAVE_CAIRO HAVE_DGL HAVE_X11 DGL_NO_SHARED_RESOURCES)
    target_include_directories(${name}_ui PRIVATE "${info_dir}" "${build}"
        "${_dpf}/distrho" "${_dpf}/dgl" "${_dpf}/dgl/src/pugl-upstream/include"
        "${X11_SYSROOT}/include" "${X11_SYSROOT}/include/cairo")
    target_link_libraries(${name}_ui PRIVATE grc_x11_ui_libs Xext Xrandr)
endfunction()
