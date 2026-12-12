package io.github.xororz.localdream.community

/**
 * One master switch for the public image community.
 *
 * The gallery is a user-generated-content surface. When it is turned off:
 *  - no gallery entry is rendered anywhere in the app;
 *  - the legacy "gallery" route renders a neutral 404 page instead of the
 *    feed, so a stale shortcut/deep link cannot reopen it;
 *  - upload, bounty, favorites and purchase flows are unreachable because the
 *    whole screen is never composed.
 *
 * Keep this in one place; do not scatter ad-hoc booleans across screens.
 */
object CommunityGate {
    const val IMAGE_GALLERY_ENABLED = false
}
