package com.framecut.extractor;

import android.content.Context;
import android.view.LayoutInflater;
import android.view.View;
import android.view.ViewGroup;
import android.widget.BaseAdapter;
import android.widget.ImageView;
import android.widget.LinearLayout;
import android.widget.TextView;
import java.util.List;

public class FrameAdapter extends BaseAdapter {

    public interface OnPreviewClickListener {
        void onPreviewClick(FrameItem item);
    }

    private final LayoutInflater inflater;
    private final List<FrameItem> items;
    private final OnPreviewClickListener previewListener;

    public FrameAdapter(Context context, List<FrameItem> items, OnPreviewClickListener previewListener) {
        this.inflater = LayoutInflater.from(context);
        this.items = items;
        this.previewListener = previewListener;
    }

    @Override
    public int getCount() {
        return items.size();
    }

    @Override
    public FrameItem getItem(int position) {
        return items.get(position);
    }

    @Override
    public long getItemId(int position) {
        return items.get(position).index;
    }

    @Override
    public View getView(int position, View convertView, ViewGroup parent) {
        ViewHolder holder;
        if (convertView == null) {
            convertView = inflater.inflate(R.layout.item_frame, parent, false);
            holder = new ViewHolder();
            holder.cardRoot = convertView.findViewById(R.id.cardRoot);
            holder.imgThumb = convertView.findViewById(R.id.imgThumb);
            holder.badgeCheck = convertView.findViewById(R.id.badgeCheck);
            holder.btnPreview = convertView.findViewById(R.id.btnPreview);
            holder.txtIndex = convertView.findViewById(R.id.txtIndex);
            holder.txtTime = convertView.findViewById(R.id.txtTime);
            convertView.setTag(holder);
        } else {
            holder = (ViewHolder) convertView.getTag();
        }

        final FrameItem item = items.get(position);
        holder.imgThumb.setImageBitmap(item.thumb);
        holder.txtIndex.setText(item.getFormattedIndex());
        holder.txtTime.setText(item.getFormattedTime());

        if (item.selected) {
            holder.cardRoot.setBackgroundResource(R.drawable.bg_frame_card_selected);
            holder.badgeCheck.setBackgroundResource(R.drawable.bg_btn_primary);
            holder.badgeCheck.setText("\u2713");
        } else {
            holder.cardRoot.setBackgroundResource(R.drawable.bg_frame_card);
            holder.badgeCheck.setBackgroundResource(R.drawable.bg_btn_secondary);
            holder.badgeCheck.setText("");
        }

        holder.btnPreview.setOnClickListener(v -> {
            if (previewListener != null) {
                previewListener.onPreviewClick(item);
            }
        });

        return convertView;
    }

    private static class ViewHolder {
        LinearLayout cardRoot;
        ImageView imgThumb;
        TextView badgeCheck;
        TextView btnPreview;
        TextView txtIndex;
        TextView txtTime;
    }
}
