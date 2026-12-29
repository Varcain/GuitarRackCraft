/*
 * Copyright (C) 2026 Kamil Lulko <kamil.lulko@gmail.com>
 *
 * This file is part of Guitar RackCraft.
 *
 * Guitar RackCraft is free software: you can redistribute it and/or modify
 * it under the terms of the GNU General Public License as published by
 * the Free Software Foundation, either version 3 of the License, or
 * (at your option) any later version.
 *
 * Guitar RackCraft is distributed in the hope that it will be useful,
 * but WITHOUT ANY WARRANTY; without even the implied warranty of
 * MERCHANTABILITY or FITNESS FOR A PARTICULAR PURPOSE. See the
 * GNU General Public License for more details.
 *
 * You should have received a copy of the GNU General Public License
 * along with Guitar RackCraft. If not, see <https://www.gnu.org/licenses/>.
 */

#pragma once

#include <condition_variable>
#include <memory>
#include <mutex>
#include <atomic>
#include <string>
#include <unordered_map>
#include "lv2/LV2PluginUI.h"

namespace guitarrackcraft {

class PluginChain;

class PluginUIManager {
public:
    PluginUIManager() = default;
    ~PluginUIManager() = default;

    void setChain(PluginChain* chain) { chain_ = chain; }

    /** Resolve the rack slot before the asynchronous X11 startup delay. */
    int64_t beginCreatePluginUI(int pluginIndex, int displayNumber);
    bool createPluginUI(int64_t request, int displayNumber,
                        unsigned long parentWindowId,
                        const std::string& nativeLibDir = std::string(),
                        const std::string& x11LibsDir = std::string());

    void destroyPluginUI(int pluginIndex);

    /** Cancel delayed creation and drain any running create/cleanup for the
     *  display before returning. Call on the teardown executor. */
    void destroyPluginUIForDisplay(int displayNumber);

    bool idleAllUIs();

    /** Set the DSP parameter and notify the editor of that same instance. */
    void setParameter(int pluginIndex, uint32_t portIndex, float value);

    /** Get UI entry for a plugin (for checking if UI exists). */
    bool hasUIForPlugin(int pluginIndex) const;

    /** Result of polling for a pending file request from any plugin UI. */
    struct FileRequest {
        int pluginIndex;
        std::string propertyUri;
    };

    /** Poll all UIs for a pending file request (ui:requestValue).
     *  Returns true if a request was found (written to 'out'). */
    bool pollFileRequest(FileRequest& out);

    /** Deliver a file path to a plugin UI via patch:Set atom.
     *  Posts the delivery to the X11 display thread. */
    void deliverFileToUI(int pluginIndex, const std::string& propertyUri, const std::string& filePath);

    /** Invalidate the editor before the chain releases its DSP. Display
     *  teardown will clean up the detached UI on its own thread. */
    bool removePlugin(int pluginIndex);

private:
    void shutdownAndCleanupUI(std::unique_ptr<LV2PluginUI> uiToDestroy,
                              int displayNumber,
                              int pluginIndex);

    // A chain edit moves unique_ptrs, never the DSP objects. Each editor
    // gets a fresh binding, even when a display or DSP address is reused.
    using Binding = std::shared_ptr<std::atomic<IPlugin*>>;
    struct UIEntry {
        std::unique_ptr<LV2PluginUI> ui;
        Binding binding;
        std::mutex access;
        void detach();
    };

    using Editors = std::unordered_map<int, std::shared_ptr<UIEntry>>; // by X11 display
    Editors::iterator findEditor(IPlugin* plugin);
    void postToEditor(std::unique_lock<std::mutex>& lock, IPlugin* plugin,
                      std::function<void(LV2PluginUI&)> task);

    PluginChain* chain_ = nullptr;
    Editors editors_;
    mutable std::mutex uiMutex_;
    // Creation can wait on X11. Only removal or another creation for this
    // same instance needs to wait for its instantiate/resize to finish.
    struct Instance {
        std::mutex creation;
        IPlugin* plugin = nullptr;
        int64_t latestRequest = 0;
    };
    struct Request {
        int64_t token;
        std::shared_ptr<Instance> instance;
        bool running = false;
        bool cancelled = false;
    };
    int64_t nextRequest_ = 0;
    std::unordered_map<int, Request> pending_;
    std::condition_variable displayIdle_;
    std::unordered_map<int, int> cleaning_; // includes editors displaced by a new display
    void finishCreation(int displayNumber);
    std::unordered_map<IPlugin*, std::shared_ptr<Instance>> instances_;
    std::shared_ptr<UIEntry> takeEditor(Editors::iterator it);
    void cleanupEditor(std::shared_ptr<UIEntry> entry, int displayNumber);
};

} // namespace guitarrackcraft
