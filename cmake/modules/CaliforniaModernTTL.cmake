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

execute_process(COMMAND "${TTLGEN}" OUTPUT_VARIABLE ttl COMMAND_ERROR_IS_FATAL ANY)

# Android rewrites only manifest.ttl. A second binary URI here can cause
# Lilv to load the relative path instead of the staged Android library.
string(REPLACE "lv2:binary <california_modern.so> ;" "" ttl "${ttl}")
if(ttl MATCHES "lv2:binary")
    message(FATAL_ERROR "Unexpected binary declaration in California Modern metadata")
endif()

# Match upstream's stable automation symbol and enable-port properties, and
# classify the plugin alongside Racktifier in the amplifier browser.
string(REPLACE "\"Output_7\"" "\"Output_8\"" ttl "${ttl}")
string(REPLACE "lv2:symbol \"Power_8\" ;"
    "lv2:symbol \"Power_8\" ;\n        lv2:portProperty lv2:toggled ; lv2:designation lv2:enabled ;"
    ttl "${ttl}")
string(REPLACE "a lv2:Plugin ;" "a lv2:Plugin, lv2:AmplifierPlugin ;" ttl "${ttl}")
foreach(required "\"Output_8\"" "lv2:designation lv2:enabled" "lv2:AmplifierPlugin")
    string(FIND "${ttl}" "${required}" position)
    if(position EQUAL -1)
        message(FATAL_ERROR "Unexpected California Modern metadata, missing ${required}")
    endif()
endforeach()
file(WRITE "${OUTPUT}" "${ttl}")
