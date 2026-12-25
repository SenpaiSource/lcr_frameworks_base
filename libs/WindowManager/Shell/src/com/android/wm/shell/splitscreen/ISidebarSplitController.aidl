/*
 * Copyright (C) 2026 Lunaris CLO
 *
 * Licensed under the Apache License, Version 2.0 (the "License");
 * you may not use this file except in compliance with the License.
 * You may obtain a copy of the License at
 *
 *      http://www.apache.org/licenses/LICENSE-2.0
 *
 * Unless required by applicable law or agreed to in writing, software
 * distributed under the License is distributed on an "AS IS" BASIS,
 * WITHOUT WARRANTIES OR CONDITIONS OF ANY KIND, either express or implied.
 * See the License for the specific language governing permissions and
 * limitations under the License.
 */

package com.android.wm.shell.splitscreen;

import android.app.PendingIntent;
import android.content.Intent;

/**
 * Remote interface allowing the system Sidebar to drive a live split-screen drag preview
 * of the current foreground app and commit or cancel a split-screen drop.
 */
interface ISidebarSplitController {

    /**
     * Locks onto the currently visible split-eligible fullscreen task (or active split session).
     * Returns true if split drop is available.
     */
    boolean beginDragPreview(IBinder clientToken);

    /**
     * Updates the target drop position while the user is dragging an app icon from the sidebar.
     *   0 (SPLIT_POSITION_TOP_OR_LEFT): dragged app at top/left -> existing app shifts down/right.
     *   1 (SPLIT_POSITION_BOTTOM_OR_RIGHT): dragged app at bottom/right -> existing app shifts up/left.
     *  -1 (SPLIT_POSITION_UNDEFINED): cancel zone -> existing app springs back to fullscreen.
     */
    oneway void updateDragTarget(int dropPosition);

    /**
     * Commits the split-screen drop by launching the dragged app into dropPosition.
     */
    oneway void commitDrop(in PendingIntent intent, int userId, in Intent fillInIntent,
            int dropPosition);

    /**
     * Cancels the live preview and smoothly animates the existing app back to fullscreen.
     */
    oneway void cancelDragPreview();
}
