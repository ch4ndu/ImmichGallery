package com.udnahc.immichgallery.ui.component

import androidx.compose.animation.AnimatedVisibility
import androidx.compose.animation.EnterTransition
import androidx.compose.animation.ExitTransition
import androidx.compose.animation.ExperimentalSharedTransitionApi
import androidx.compose.animation.SharedTransitionScope
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.aspectRatio
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.tooling.preview.Preview
import com.udnahc.immichgallery.canDrawGalleryImages
import com.udnahc.immichgallery.domain.model.Asset
import com.udnahc.immichgallery.domain.model.AssetType
import com.udnahc.immichgallery.ui.theme.Dimens
import com.udnahc.immichgallery.ui.util.LocalPhotoBoundsTween
import com.udnahc.immichgallery.ui.util.rememberPhotoBoundsTransform
import immichgallery.composeapp.generated.resources.Res
import immichgallery.composeapp.generated.resources.detail_video
import immichgallery.composeapp.generated.resources.edited_photo
import immichgallery.composeapp.generated.resources.ic_edit
import immichgallery.composeapp.generated.resources.ic_play
import immichgallery.composeapp.generated.resources.ic_stack
import immichgallery.composeapp.generated.resources.stack_count
import org.jetbrains.compose.resources.painterResource
import org.jetbrains.compose.resources.stringResource

private const val VIDEO_OVERLAY_ALPHA = 0.5f
private const val BADGE_ALPHA = 0.6f

@OptIn(ExperimentalSharedTransitionApi::class)
@Composable
fun ThumbnailCell(
    asset: Asset,
    onClick: () -> Unit,
    modifier: Modifier = Modifier,
    contentScale: ContentScale = ContentScale.Fit,
    sharedTransitionScope: SharedTransitionScope? = null,
    transitionAssetId: String? = null,
    hiddenAssetId: String? = null,
) {
    val transitionScope = sharedTransitionScope
    if (transitionScope != null && transitionAssetId == asset.id) {
        // Per-cell AnimatedVisibility is only needed for cells participating in
        // the shared-element transition. Normal scrolling uses the plain path
        // below to avoid transition bookkeeping for every thumbnail.
        AnimatedVisibility(
            visible = hiddenAssetId != asset.id,
            // Snap on both enter and exit. The shared element hoists the cell's
            // content into the overlay during transitions, so the in-place cell
            // can appear/disappear instantly without a visible fade. Fading here
            // (especially on exit during pager swipes) leaves cells mid-animation
            // when dismiss fires, producing visible "flashes" on the grid.
            enter = EnterTransition.None,
            exit = ExitTransition.None,
            modifier = modifier,
        ) {
            // sharedElement is attached to the Box (with fillMaxSize) rather than
            // the Image (with matchParentSize). The matchParentSize + sharedElement
            // combination caused the grid-side source bounds to be miscaptured at
            // 2×cell_Y in screens that re-enter the nav composable (Album), which
            // made the open transition fly in from off-screen below.
            val boundsTransform = rememberPhotoBoundsTransform()
            // Only hoist the shared element to the overlay layer during genuine
            // open/dismiss animations; otherwise (steady-state / pager swipe)
            // keep it in-place so a mid-browse AV transition can't render a
            // "ghost" thumbnail above the detail image.
            val hoistInOverlay = LocalPhotoBoundsTween.current
            val boxModifier = with(transitionScope) {
                Modifier.fillMaxSize().sharedElement(
                    transitionScope.rememberSharedContentState(key = photoTransitionKey(asset.id)),
                    animatedVisibilityScope = this@AnimatedVisibility,
                    boundsTransform = boundsTransform,
                    renderInOverlayDuringTransition = hoistInOverlay,
                )
            }
            ThumbnailCellContent(asset, onClick, boxModifier, contentScale)
        }
    } else {
        ThumbnailCellContent(
            asset = asset,
            onClick = onClick,
            modifier = modifier,
            contentScale = contentScale
        )
    }
}

@Composable
private fun ThumbnailCellContent(
    asset: Asset,
    onClick: () -> Unit,
    modifier: Modifier = Modifier,
    contentScale: ContentScale = ContentScale.Fit
) {
    val source = asset.currentThumbnailSource()
    val presentation = LocalThumbnailPresentation.current
    val thumbnail = if (canDrawGalleryImages) rememberGridThumbnail(source) else null
    Box(modifier = modifier.clickable {
        if (thumbnail != null) presentation?.capture(source, thumbnail.displayed)
        onClick()
    }) {
        if (thumbnail != null) {
            AdaptiveThumbnail(
                source = source,
                contentDescription = asset.fileName,
                contentScale = contentScale,
                modifier = Modifier.matchParentSize(),
                gridState = thumbnail
            )
        } else {
            Box(Modifier.matchParentSize().background(MaterialTheme.colorScheme.surfaceVariant))
        }
        if (asset.type == AssetType.VIDEO) {
            Icon(
                painter = painterResource(Res.drawable.ic_play),
                contentDescription = stringResource(Res.string.detail_video),
                tint = Color.White,
                modifier = Modifier
                    .align(Alignment.Center)
                    .size(Dimens.playIconSize)
                    .background(Color.Black.copy(alpha = VIDEO_OVERLAY_ALPHA), CircleShape)
                    .padding(Dimens.playIconPadding)
            )
        }
        if (asset.type == AssetType.IMAGE && source.isEdited &&
            source.revision?.needsRefresh != true && thumbnail?.displayed != null
        ) {
            Icon(
                painter = painterResource(Res.drawable.ic_edit),
                contentDescription = stringResource(Res.string.edited_photo),
                tint = Color.White,
                modifier = Modifier
                    .align(Alignment.TopStart)
                    .padding(Dimens.smallSpacing)
                    .background(Color.Black.copy(alpha = BADGE_ALPHA), RoundedCornerShape(Dimens.smallSpacing))
                    .padding(Dimens.smallSpacing)
                    .size(Dimens.stackBadgeIconSize)
            )
        }
        if (asset.stackCount > 1) {
            Row(
                modifier = Modifier
                    .align(Alignment.TopEnd)
                    .padding(Dimens.smallSpacing)
                    .background(
                        Color.Black.copy(alpha = BADGE_ALPHA),
                        RoundedCornerShape(Dimens.smallSpacing)
                    )
                    .padding(
                        horizontal = Dimens.smallSpacing,
                        vertical = Dimens.stackBadgePaddingVertical
                    ),
                verticalAlignment = Alignment.CenterVertically
            ) {
                Icon(
                    painter = painterResource(Res.drawable.ic_stack),
                    contentDescription = stringResource(Res.string.stack_count),
                    tint = Color.White,
                    modifier = Modifier.size(Dimens.stackBadgeIconSize)
                )
                Text(
                    text = "${asset.stackCount}",
                    color = Color.White,
                    style = MaterialTheme.typography.labelSmall,
                    modifier = Modifier.padding(start = Dimens.stackBadgePaddingVertical)
                )
            }
        }
    }
}

@Preview
@Composable
private fun ThumbnailCellPreview() {
    ThumbnailCell(
        asset = Asset(
            id = "1",
            type = AssetType.IMAGE,
            fileName = "photo.jpg",
            createdAt = "",
            thumbnailUrl = "",
            originalUrl = ""
        ),
        onClick = {},
        modifier = Modifier.aspectRatio(1f)
    )
}

@Preview
@Composable
private fun ThumbnailCellVideoPreview() {
    ThumbnailCell(
        asset = Asset(
            id = "2",
            type = AssetType.VIDEO,
            fileName = "video.mp4",
            createdAt = "",
            thumbnailUrl = "",
            originalUrl = "",
            stackCount = 3
        ),
        onClick = {},
        modifier = Modifier.aspectRatio(1f)
    )
}
