// Copyright 2026 The Bone Authors
// Use of this source code is governed by the MIT license that can be found in
// the LICENSE file.

#include "bone/android/switcher/bone_switcher_scene_layer.h"

#include <algorithm>
#include <utility>

#include "cc/slim/layer.h"
#include "cc/slim/solid_color_layer.h"
#include "chrome/browser/android/compositor/layer/content_layer.h"
#include "chrome/browser/android/compositor/tab_content_manager.h"
#include "ui/gfx/geometry/point_f.h"
#include "ui/gfx/geometry/rounded_corners_f.h"
#include "ui/gfx/geometry/size.h"
#include "ui/gfx/geometry/transform.h"

// Must come after all headers that specialize FromJniType() / ToJniType().
#include "chrome/android/chrome_jni_headers/BoneSwitcherSceneLayer_jni.h"

using base::android::JavaRef;

namespace bone {

BoneSwitcherSceneLayer::Card::Card() = default;
BoneSwitcherSceneLayer::Card::Card(Card&&) = default;
BoneSwitcherSceneLayer::Card& BoneSwitcherSceneLayer::Card::operator=(Card&&) =
    default;
BoneSwitcherSceneLayer::Card::~Card() = default;

BoneSwitcherSceneLayer::BoneSwitcherSceneLayer(JNIEnv* env,
                                               const JavaRef<jobject>& jobj)
    : SceneLayer(env, jobj) {}

BoneSwitcherSceneLayer::~BoneSwitcherSceneLayer() = default;

void BoneSwitcherSceneLayer::SetTabContentManager(
    JNIEnv* env,
    const JavaRef<jobject>& jtab_content_manager) {
  tab_content_manager_ =
      android::TabContentManager::FromJavaObject(jtab_content_manager);
}

void BoneSwitcherSceneLayer::BeginFrame(JNIEnv* env,
                                        int32_t background_color) {
  background_color_ = static_cast<SkColor>(background_color);
  for (auto& [id, card] : cards_) {
    card.used = false;
  }
  // Cards are re-added in the order they are put, which is the drawing order.
  layer()->RemoveAllChildren();
}

void BoneSwitcherSceneLayer::PutCard(JNIEnv* env,
                                     int32_t tab_id,
                                     bool can_use_live_layer,
                                     bool has_content,
                                     int32_t card_color,
                                     float x,
                                     float y,
                                     float width,
                                     float height,
                                     float scale_x,
                                     float scale_y,
                                     float radius,
                                     float alpha,
                                     float dim_alpha) {
  if (!tab_content_manager_ || scale_x <= 0.f || scale_y <= 0.f) {
    return;
  }
  auto it = cards_.find(tab_id);
  if (it == cards_.end()) {
    Card card;
    card.clip = cc::slim::Layer::Create();
    card.clip->SetMasksToBounds(true);
    card.clip->SetTransformOrigin(gfx::PointF());
    card.fill = cc::slim::SolidColorLayer::Create();
    card.fill->SetIsDrawable(true);
    card.content = android::ContentLayer::Create(tab_content_manager_);
    card.dim = cc::slim::SolidColorLayer::Create();
    card.dim->SetIsDrawable(true);
    card.clip->AddChild(card.fill);
    card.clip->AddChild(card.content->layer());
    card.clip->AddChild(card.dim);
    it = cards_.emplace(tab_id, std::move(card)).first;
  }
  Card& card = it->second;
  card.used = true;

  gfx::Size bounds(static_cast<int>(width + 0.5f),
                   static_cast<int>(height + 0.5f));
  card.clip->SetPosition(gfx::PointF(x, y));
  card.clip->SetBounds(bounds);
  // Strictly 2D scale (cc::slim::Layer::SetTransform CHECKs Is2dTransform()).
  card.clip->SetTransform(gfx::Transform::MakeScale(scale_x, scale_y));
  // Corner radii are in layer space, before the scale.
  float min_scale = std::max(0.01f, std::min(scale_x, scale_y));
  card.clip->SetRoundedCorner(gfx::RoundedCornersF(radius / min_scale));
  card.clip->SetOpacity(alpha);

  card.fill->SetBounds(bounds);
  card.fill->SetBackgroundColor(
      SkColor4f::FromColor(static_cast<SkColor>(card_color)));

  // ContentLayer asks TabContentManager for the static layer, which DCHECKs
  // unless the id was registered as visible; the layout says when it was not.
  card.content->layer()->SetHideLayerAndSubtree(!has_content);
  if (has_content) {
    card.content->SetProperties(
        tab_id, /*can_use_thumbnail=*/true,
        can_use_live_layer ? tab_content_manager_->GetLiveLayer(tab_id)
                           : nullptr);
  }

  float clamped_dim = std::clamp(dim_alpha, 0.f, 0.85f);
  card.dim->SetBounds(bounds);
  card.dim->SetHideLayerAndSubtree(clamped_dim <= 0.001f);
  if (clamped_dim > 0.001f) {
    card.dim->SetBackgroundColor(SkColor4f{0.f, 0.f, 0.f, clamped_dim});
  }

  layer()->AddChild(card.clip);
}

void BoneSwitcherSceneLayer::EndFrame(JNIEnv* env) {
  base::EraseIf(cards_, [](const auto& entry) {
    if (entry.second.used) {
      return false;
    }
    entry.second.clip->RemoveFromParent();
    return true;
  });
}

bool BoneSwitcherSceneLayer::ShouldShowBackground() {
  return true;
}

SkColor BoneSwitcherSceneLayer::GetBackgroundColor() {
  return background_color_;
}

static int64_t JNI_BoneSwitcherSceneLayer_Init(JNIEnv* env,
                                               const JavaRef<jobject>& jobj) {
  // Binds to the Java object, which takes ownership.
  BoneSwitcherSceneLayer* scene_layer = new BoneSwitcherSceneLayer(env, jobj);
  return reinterpret_cast<intptr_t>(scene_layer);
}

}  // namespace bone

DEFINE_JNI(BoneSwitcherSceneLayer)
