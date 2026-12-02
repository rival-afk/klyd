package com.rivalafk.klyd;

import android.view.LayoutInflater;
import android.view.View;
import android.view.ViewGroup;
import android.widget.ImageView;
import android.widget.TextView;

import androidx.annotation.NonNull;
import androidx.core.content.ContextCompat;
import androidx.recyclerview.widget.RecyclerView;

import java.util.ArrayList;
import java.util.List;

public final class TrackAdapter extends RecyclerView.Adapter<TrackAdapter.VH> {
    public static final class Row {
        public final Track track;
        public final int queueIndex;
        public final String subtitle;

        public Row(Track track, int queueIndex, String subtitle) {
            this.track = track;
            this.queueIndex = queueIndex;
            this.subtitle = subtitle;
        }
    }

    public interface OnPick {
        void pick(int queueIndex);
    }

    private final List<Row> rows = new ArrayList<>();
    private final OnPick onPick;

    public TrackAdapter(OnPick onPick) { this.onPick = onPick; }

    public void submit(List<Row> data) {
        rows.clear();
        rows.addAll(data);
        notifyDataSetChanged();
    }

    @NonNull
    @Override
    public VH onCreateViewHolder(@NonNull ViewGroup parent, int viewType) {
        View v = LayoutInflater.from(parent.getContext())
                .inflate(R.layout.item_track, parent, false);
        return new VH(v);
    }

    @Override
    public void onBindViewHolder(@NonNull VH h, int position) {
        Row r = rows.get(position);
        h.title.setText(r.track.title);
        h.subtitle.setText(r.subtitle);
        ArtworkLoader.loadInto(h.art, r.track, 112);

        boolean playing = PlayerController.get().getIndex() == r.queueIndex
                && PlayerController.get().isPlaying();
        h.marker.setImageResource(playing ? R.drawable.ic_equalizer : R.drawable.ic_more);
        h.marker.setColorFilter(ContextCompat.getColor(h.itemView.getContext(),
                playing ? R.color.text : R.color.text_3));

        h.itemView.setOnClickListener(v -> onPick.pick(r.queueIndex));
    }

    @Override
    public int getItemCount() { return rows.size(); }

    static final class VH extends RecyclerView.ViewHolder {
        final ImageView art;
        final TextView title;
        final TextView subtitle;
        final ImageView marker;

        VH(View v) {
            super(v);
            art = v.findViewById(R.id.row_art);
            title = v.findViewById(R.id.row_title);
            subtitle = v.findViewById(R.id.row_subtitle);
            marker = v.findViewById(R.id.row_marker);
            ViewUtils.round(art, 12f);
        }
    }
}
