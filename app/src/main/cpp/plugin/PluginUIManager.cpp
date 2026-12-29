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

#include "PluginUIManager.h"
#include "PluginChain.h"
#include "../x11/X11Worker.h"
#include "../x11/X11NativeDisplay.h"
#include <android/log.h>
#include <algorithm>

#define LOG_TAG "PluginUIManager"
#define LOGI(...) __android_log_print(ANDROID_LOG_INFO, LOG_TAG, __VA_ARGS__)

namespace guitarrackcraft {

int64_t PluginUIManager::beginCreatePluginUI(int pluginIndex, int displayNumber) {
    std::lock_guard lock(uiMutex_);
    auto* plugin = chain_->getPlugin(pluginIndex);
    if (!plugin) return 0;
    auto it = pending_.find(displayNumber);
    if (it != pending_.end() && it->second.running) return 0;
    auto& instance = instances_[plugin];
    if (!instance) {
        instance = std::make_shared<Instance>();
        instance->plugin = plugin;
    }
    instance->latestRequest = ++nextRequest_;
    pending_[displayNumber] = {nextRequest_, instance};
    return nextRequest_;
}

// Called with uiMutex_ held, after the last operation on the X11 display.
void PluginUIManager::finishCreation(int displayNumber) {
    pending_.erase(displayNumber);
    displayIdle_.notify_all();
}

bool PluginUIManager::createPluginUI(int64_t request, int displayNumber,
                                     unsigned long parentWindowId,
                                     const std::string& nativeLibDir,
                                     const std::string& x11LibsDir)
{
    std::unique_lock lock(uiMutex_);
    auto pending = pending_.find(displayNumber);
    if (pending == pending_.end() || pending->second.token != request ||
        pending->second.running) return false;
    auto instance = pending->second.instance;
    pending->second.running = true;
    lock.unlock();

    std::lock_guard creating(instance->creation);
    lock.lock();
    auto cancelled = [&] {
        return instance->latestRequest != request || pending_.at(displayNumber).cancelled;
    };
    auto* plugin = instance->plugin;
    if (!plugin || cancelled()) {
        finishCreation(displayNumber);
        return false;
    }
    lock.unlock();

    PluginInfo info = plugin->getInfo();
    if (!info.hasX11Ui || info.x11UiBinaryPath.empty()) {
        lock.lock();
        finishCreation(displayNumber);
        return false;
    }

    // Only displace an existing editor once the intended DSP is pinned.
    lock.lock();
    if (cancelled()) {
        finishCreation(displayNumber);
        return false;
    }
    auto previous = findEditor(plugin);
    int previousDisplay = previous == editors_.end() ? -1 : previous->first;
    auto old = takeEditor(previous);
    auto displaced = takeEditor(editors_.find(displayNumber));
    lock.unlock();
    if (old) cleanupEditor(std::move(old), previousDisplay);
    if (displaced) cleanupEditor(std::move(displaced), displayNumber);

    LOGI("createPluginUI: path=%s uiUri=%s", info.x11UiBinaryPath.c_str(), info.x11UiUri.c_str());

    auto ui = std::make_unique<LV2PluginUI>();
    auto binding = std::make_shared<std::atomic<IPlugin*>>(plugin);
    // Check the binding *inside* the chain lock. Removal invalidates it
    // before acquiring the exclusive chain lock to release the instance.
    auto paramCb = [chain = chain_, binding](uint32_t portIndex, float value) {
        std::shared_lock lock(*chain->getChainMutex());
        if (auto* p = binding->load()) p->setParameter(portIndex, value);
    };
    ui->setAtomCallback([chain = chain_, binding](uint32_t, uint32_t size, const void* data) {
        std::shared_lock lock(*chain->getChainMutex());
        if (auto* p = binding->load()) p->injectAtom(data, size);
    });

    LOGI("createPluginUI: posting instantiate to display's pluginUI thread");

    LV2PluginUI* uiPtr = ui.get();
    std::string binaryPath = info.x11UiBinaryPath;
    std::string uiUri = info.x11UiUri;
    std::string pluginId = info.id;
    std::string nativeLib = nativeLibDir;
    std::string x11Lib = x11LibsDir;

    bool ok = false;
    withDisplayPostTaskAndWait(displayNumber, [
        &ok, uiPtr, &binaryPath, &uiUri, &pluginId, displayNumber, parentWindowId,
        plugin, &paramCb, &nativeLib, &x11Lib]() {
        LOGI("createPluginUI: running instantiate on pluginUI thread");
        ok = uiPtr->instantiate(
            binaryPath, uiUri, pluginId, displayNumber, parentWindowId,
            plugin, paramCb, nativeLib, x11Lib
        );
        LOGI("createPluginUI: instantiate returned ok=%d on pluginUI thread", ok ? 1 : 0);
        if (ok) {
            uiPtr->triggerResize();
            LOGI("createPluginUI: triggerResize called on pluginUI thread");
        }
    });
    LOGI("createPluginUI: instantiate completed with ok=%d", ok ? 1 : 0);

    lock.lock();
    if (!ok || cancelled()) {
        binding->store(nullptr);
        lock.unlock();
        if (ok) {
            ui->clearPlugin();
            shutdownAndCleanupUI(std::move(ui), displayNumber, -1);
        }
        lock.lock();
        finishCreation(displayNumber);
        return false;
    }

    auto entry = std::make_shared<UIEntry>();
    entry->ui = std::move(ui);
    entry->binding = binding;
    editors_.emplace(displayNumber, entry);
    lock.unlock();

    withDisplaySetIdleCallback(displayNumber, [chain = chain_, weak = std::weak_ptr(entry)]() {
        auto entry = weak.lock();
        if (!entry) return;
        std::lock_guard access(entry->access);
        if (!entry->binding->load()) return;
        auto& editor = *entry->ui;
        if (editor.isValid()) {
            editor.idle();
            editor.syncOutputPorts(chain->getChainMutex());
        }
    });
    guitarrackcraft::withDisplayRequestFrame(displayNumber);

    lock.lock();
    bool ready = !cancelled();
    finishCreation(displayNumber);
    return ready;
}

void PluginUIManager::shutdownAndCleanupUI(std::unique_ptr<LV2PluginUI> uiToDestroy,
                                           int displayNumber,
                                           int pluginIndex) {
    if (displayNumber >= 0) {
        withDisplaySetIdleCallback(displayNumber, nullptr);
        LOGI("destroyPluginUI: cleared idle callback on display=%d", displayNumber);
    }

    if (uiToDestroy) {
        LOGI("destroyPluginUI: graceful shutdown for pluginIndex=%d display=%d (SYNCHRONOUS)", pluginIndex, displayNumber);
        bool posted = false;
        if (displayNumber >= 0) {
            auto uiShared = std::make_shared<std::unique_ptr<LV2PluginUI>>(std::move(uiToDestroy));
            posted = withDisplayPostTaskAndWait(displayNumber, [uiShared, displayNumber]() {
                LOGI("destroyPluginUI: Phase 1 - stopping plugin event loop on pluginUI thread");
                if (uiShared && *uiShared) {
                    (*uiShared)->gracefulShutdown(displayNumber, 1000);
                    LOGI("destroyPluginUI: Phase 2 - running final cleanup on pluginUI thread");
                    (*uiShared)->cleanup();
                    uiShared->reset();
                }
                LOGI("destroyPluginUI: graceful shutdown completed on pluginUI thread");
            });
            if (!posted) {
                // Display gone between our check and post — reclaim ownership for fallback
                uiToDestroy = std::move(*uiShared);
            }
        }
        if (!posted) {
            LOGI("destroyPluginUI: display gone, falling back to X11Worker");
            auto uiShared = std::make_shared<std::unique_ptr<LV2PluginUI>>(std::move(uiToDestroy));
            getX11Worker().postAndWait([uiShared, displayNumber]() {
                if (uiShared && *uiShared) {
                    (*uiShared)->gracefulShutdown(displayNumber, 1000);
                    (*uiShared)->cleanup();
                    uiShared->reset();
                }
            });
        }
        LOGI("destroyPluginUI EXIT pluginIndex=%d display=%d (graceful shutdown completed)", pluginIndex, displayNumber);
    } else {
        LOGI("destroyPluginUI EXIT pluginIndex=%d display=%d (no-op, out of range or no UI)", pluginIndex, displayNumber);
    }
}

void PluginUIManager::UIEntry::detach() {
    binding->store(nullptr);
    ui->clearPlugin();
}

PluginUIManager::Editors::iterator PluginUIManager::findEditor(IPlugin* plugin) {
    if (!plugin) return editors_.end();
    return std::find_if(editors_.begin(), editors_.end(), [plugin](const auto& pair) {
        return pair.second->binding->load() == plugin;
    });
}

void PluginUIManager::cleanupEditor(std::shared_ptr<UIEntry> entry, int displayNumber) {
    std::unique_lock access(entry->access);
    auto ui = std::move(entry->ui);
    access.unlock();
    shutdownAndCleanupUI(std::move(ui), displayNumber, -1);
    std::lock_guard lock(uiMutex_);
    if (--cleaning_.at(displayNumber) == 0) cleaning_.erase(displayNumber);
    displayIdle_.notify_all();
}

std::shared_ptr<PluginUIManager::UIEntry> PluginUIManager::takeEditor(Editors::iterator it) {
    if (it == editors_.end()) return {};
    ++cleaning_[it->first];
    auto entry = std::move(it->second);
    entry->detach();
    editors_.erase(it);
    return entry;
}

void PluginUIManager::destroyPluginUI(int pluginIndex) {
    std::unique_lock lock(uiMutex_);
    auto it = findEditor(chain_->getPlugin(pluginIndex));
    if (it == editors_.end()) return;
    int display = it->first;
    auto entry = takeEditor(it);
    lock.unlock();
    cleanupEditor(std::move(entry), display);
}

void PluginUIManager::destroyPluginUIForDisplay(int displayNumber) {
    std::unique_lock lock(uiMutex_);
    auto pending = pending_.find(displayNumber);
    if (pending != pending_.end()) {
        if (pending->second.running) pending->second.cancelled = true;
        else pending_.erase(pending);
    }
    // The creation thread may still be inside instantiate or cleaning up a
    // cancelled editor. Keep the display alive through its final X11 call.
    displayIdle_.wait(lock, [&] {
        return !pending_.count(displayNumber) && !cleaning_.count(displayNumber);
    });
    auto entry = takeEditor(editors_.find(displayNumber));
    lock.unlock();
    if (entry) cleanupEditor(std::move(entry), displayNumber);
}

bool PluginUIManager::idleAllUIs() {
    return false;
}

bool PluginUIManager::removePlugin(int pluginIndex) {
    std::unique_lock lock(uiMutex_);
    auto* plugin = chain_->getPlugin(pluginIndex);
    if (!plugin) return false;

    std::shared_ptr<Instance> instance;
    std::unique_lock<std::mutex> creating;
    auto current = instances_.find(plugin);
    if (current != instances_.end()) {
        instance = current->second;
        lock.unlock();
        creating = std::unique_lock(instance->creation);
        lock.lock();
        if (!instance->plugin) return false;
        instance->plugin = nullptr;
        instances_.erase(plugin);
    }
    auto it = findEditor(plugin);
    if (it != editors_.end()) it->second->detach();
    return chain_->removePlugin(plugin);
}

void PluginUIManager::postToEditor(std::unique_lock<std::mutex>& lock, IPlugin* plugin,
                                   std::function<void(LV2PluginUI&)> task) {
    auto it = findEditor(plugin);
    if (it == editors_.end()) return;
    int display = it->first;
    std::weak_ptr<UIEntry> weak = it->second;
    lock.unlock();
    withDisplayPostTask(display, [weak, task = std::move(task)] {
        auto entry = weak.lock();
        if (!entry) return;
        std::lock_guard access(entry->access);
        if (entry->binding->load() && entry->ui->isValid()) task(*entry->ui);
    });
}

void PluginUIManager::setParameter(int pluginIndex, uint32_t portIndex, float value) {
    std::unique_lock lock(uiMutex_);
    auto* plugin = chain_->setParameter(pluginIndex, portIndex, value);
    postToEditor(lock, plugin, [portIndex, value](LV2PluginUI& ui) {
        ui.portEvent(portIndex, value);
    });
}

bool PluginUIManager::hasUIForPlugin(int pluginIndex) const {
    std::lock_guard lock(uiMutex_);
    auto* plugin = chain_->getPlugin(pluginIndex);
    return plugin && std::any_of(editors_.begin(), editors_.end(), [plugin](const auto& pair) {
        return pair.second->binding->load() == plugin;
    });
}

bool PluginUIManager::pollFileRequest(FileRequest& out) {
    std::unique_lock lock(uiMutex_, std::try_to_lock);
    if (!lock) return false;
    for (auto& [display, entry] : editors_) {
        std::unique_lock access(entry->access, std::try_to_lock);
        if (!access) continue;
        auto* plugin = entry->binding->load();
        if (!plugin || !entry->ui->isValid()) continue;
        int index = chain_->tryGetPluginIndex(plugin);
        if (index < 0) continue;
        auto uri = entry->ui->getPendingFileRequest();
        if (!uri.empty()) {
            out = {index, std::move(uri)};
            return true;
        }
    }
    return false;
}

void PluginUIManager::deliverFileToUI(int pluginIndex, const std::string& propertyUri,
                                      const std::string& filePath) {
    std::unique_lock lock(uiMutex_);
    postToEditor(lock, chain_->getPlugin(pluginIndex), [propertyUri, filePath](LV2PluginUI& ui) {
        ui.deliverFilePath(propertyUri, filePath);
    });
}

} // namespace guitarrackcraft
